package com.md.agentplatform.server.tool.container.image;

import com.md.agentplatform.server.config.EnvironmentProperties.K8s;
import com.md.agentplatform.server.config.EnvironmentProperties.Rancher;
import com.md.agentplatform.server.config.EnvironmentRegistry;
import com.md.agentplatform.server.config.PlatformRuntimeProperties;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ImageRegistryClientTest {

    private static final String ENV = "cameroon-uat";
    private static final String TOKEN = "unit-test-only-env-token";
    private static final String RANCHER_REGISTRY_TOKEN = "unit-test-only-cmr-token";

    private HttpServer server;
    private final List<Captured> requests = new ArrayList<>();
    private volatile Responder responder;
    private PlatformRuntimeProperties runtime;
    private ImageRegistryClient client;

    @BeforeEach
    void setUp() throws IOException {
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/", exchange -> {
            String requestBody = new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8);
            requests.add(new Captured(exchange.getRequestMethod(), exchange.getRequestURI().getRawPath(),
                    exchange.getRequestURI().getRawQuery(), exchange.getRequestHeaders().getFirst("Authorization"),
                    requestBody));
            Response response = responder.handle(exchange.getRequestURI().getPath(),
                    exchange.getRequestURI().getRawQuery());
            byte[] bytes = response.body().getBytes(StandardCharsets.UTF_8);
            exchange.getResponseHeaders().add("Content-Type", "application/json; charset=utf-8");
            exchange.sendResponseHeaders(response.status(), bytes.length);
            try (OutputStream out = exchange.getResponseBody()) {
                out.write(bytes);
            }
        });
        server.start();

        runtime = new PlatformRuntimeProperties();
        runtime.getTools().getImageRegistry().setPageSize(100);
        runtime.getTools().getImageRegistry().setMaxPages(5);
        K8s k8s = config();
        client = new ImageRegistryClient(new StubRegistry(k8s), runtime);
    }

    @AfterEach
    void tearDown() {
        server.stop(0);
    }

    @Test
    void projectsUseEnvironmentCredentialsAndCmrNamespace() {
        responder = (path, query) -> Response.ok("""
                {"metadata":{"totalItems":201},"items":[{"metadata":{"name":"mtn",
                "labels":{"integrations.katanomi.dev/integration":"harbor"}},
                "spec":{"address":{"url":"harbor.example.com/mtn"}}}]}
                """);

        ImageRegistryClient.Page<ImageRegistryClient.ImageProject> page =
                client.listProjects(ENV, 2);

        assertEquals(1, page.items().size());
        assertEquals("mtn", page.items().get(0).name());
        assertEquals("harbor", page.items().get(0).integration());
        assertEquals("harbor.example.com/mtn", page.items().get(0).address());
        assertTrue(page.hasMore());
        Captured request = requests.get(0);
        assertEquals("/integrations/v1alpha1/namespaces/cmr/projects", request.path());
        assertTrue(request.query().contains("includeType=ImageRegistry"));
        assertTrue(request.query().contains("itemsPerPage=100"));
        assertTrue(request.query().contains("page=2"));
        assertEquals("Bearer " + TOKEN, request.authorization());
        assertFalse(page.toString().contains(TOKEN), "凭据不得进入工具返回模型");
    }

    @Test
    void repositoriesAndArtifactsUseFullHierarchy() {
        responder = (path, query) -> {
            if (path.endsWith("/repositories")) {
                return Response.ok("""
                        {"metadata":{"totalItems":1},"items":[{"metadata":{"name":"mindigital-risk-web",
                        "labels":{"integrations.katanomi.dev/project":"mtn"}},"spec":{"address":{}}}]}
                        """);
            }
            return Response.ok("""
                    {"metadata":{"totalItems":1},"items":[{"metadata":{"name":"135",
                    "creationTimestamp":"2026-12-17T01:02:03Z"},
                    "spec":{"address":{"url":"harbor.example.com/mtn/mindigital-risk-web:135"},
                    "properties":{"tags":[{"name":"135"}],"digest":"sha256:abc"}}}]}
                    """);
        };

        ImageRegistryClient.ImageRepository repository =
                client.listRepositories(ENV, "mtn", 1).items().get(0);
        ImageRegistryClient.ImageArtifact artifact =
                client.listArtifacts(ENV, "mtn", "mindigital-risk-web", 1).items().get(0);

        assertEquals("mindigital-risk-web", repository.name());
        assertEquals("mtn", repository.project());
        assertEquals(List.of("135"), artifact.tags());
        assertEquals("sha256:abc", artifact.digest());
        assertEquals("harbor.example.com/mtn/mindigital-risk-web:135", artifact.pullReference());
        assertEquals("/integrations/v1alpha1/namespaces/cmr/integrations/harbor/projects/mtn/repositories",
                requests.get(0).path());
        assertEquals("/integrations/v1alpha1/namespaces/cmr/integrations/harbor/projects/mtn/"
                + "repositories/mindigital-risk-web/artifacts", requests.get(1).path());
    }

    @Test
    void updateValidationScansArtifactPagesAndFindsExactTag() {
        runtime.getTools().getImageRegistry().setPageSize(1);
        responder = (path, query) -> {
            int number = query.contains("page=2") ? 2 : 1;
            String tag = number == 1 ? "old" : "135";
            return Response.ok("{\"metadata\":{\"totalItems\":2},\"items\":[{\"metadata\":{\"name\":\""
                    + tag + "\"},\"spec\":{\"properties\":{\"tags\":[{\"name\":\"" + tag + "\"}]}}}]}");
        };

        ImageRegistryClient.ImageArtifact artifact =
                client.requireArtifact(ENV, "mtn", "mindigital-risk-web", "135");

        assertEquals("135", artifact.id());
        assertEquals(2, requests.size());
        assertTrue(requests.get(1).query().contains("page=2"));

        ImageToolException missing = assertThrows(ImageToolException.class,
                () -> client.requireArtifact(ENV, "mtn", "mindigital-risk-web", "not-exists"));
        assertTrue(missing.getMessage().contains("不存在制品 tag=not-exists"), missing.getMessage());
    }

    @Test
    void authFailureHasActionableMessageAndNeverEchoesEnvironmentToken() {
        responder = (path, query) -> new Response(401, "{\"message\":\"expired\"}");

        ImageToolException error = assertThrows(ImageToolException.class,
                () -> client.listProjects(ENV, 1));

        assertTrue(error.getMessage().contains("HTTP 401"));
        assertTrue(error.getMessage().contains("k8s.token"));
        assertFalse(error.getMessage().contains(TOKEN));
    }

    @Test
    void baseUrlAcceptsSiteRootOrFullPrefix() {
        assertEquals("https://cmr.example.com/integrations/v1alpha1/namespaces",
                ImageRegistryClient.normalizeBase("https://cmr.example.com/"));
        assertEquals("https://cmr.example.com/custom/integrations/v1alpha1/namespaces",
                ImageRegistryClient.normalizeBase(
                        "https://cmr.example.com/custom/integrations/v1alpha1/"));
    }

    @Test
    void rancherEnvironmentUsesItsOwnRegistryCredentials() {
        responder = (path, query) -> Response.ok("""
                {"metadata":{"totalItems":1},"items":[]}
                """);
        Rancher rancher = new Rancher();
        rancher.setUrl("https://rancher.example.com");
        rancher.setToken("token-api-key:api-secret");
        rancher.setClusterId("local");
        rancher.setNamespace("mtn-cdi-test");
        rancher.setImageRegistryUrl("http://127.0.0.1:" + server.getAddress().getPort());
        rancher.setImageRegistryNamespace("cmr");
        rancher.setImageRegistryIntegration("harbor");
        rancher.setImageRegistryToken(RANCHER_REGISTRY_TOKEN);
        ImageRegistryClient rancherClient = new ImageRegistryClient(new RancherStubRegistry(rancher), runtime);

        ImageRegistryClient.Page<ImageRegistryClient.ImageProject> page =
                rancherClient.listProjects(ENV, 1);

        assertTrue(page.items().isEmpty());
        assertEquals("/integrations/v1alpha1/namespaces/cmr/projects", requests.get(0).path());
        assertEquals("Bearer " + RANCHER_REGISTRY_TOKEN, requests.get(0).authorization());
        assertFalse(requests.get(0).authorization().contains(rancher.getToken()));

        responder = (path, query) -> new Response(401, "{\"message\":\"expired\"}");
        ImageToolException error = assertThrows(ImageToolException.class,
                () -> rancherClient.listProjects(ENV, 1));
        assertTrue(error.getMessage().contains("rancher.imageRegistryToken"), error.getMessage());
        assertFalse(error.getMessage().contains(RANCHER_REGISTRY_TOKEN));
    }

    private K8s config() {
        K8s k8s = new K8s();
        k8s.setUrl("https://k8s.example.com/kubernetes/global");
        k8s.setNamespace("cmr-uat");
        k8s.setToken(TOKEN);
        k8s.setImageRegistryUrl("http://127.0.0.1:" + server.getAddress().getPort());
        k8s.setImageRegistryNamespace("cmr");
        k8s.setImageRegistryIntegration("harbor");
        return k8s;
    }

    private record Captured(String method, String path, String query,
                            String authorization, String body) {
    }

    private record Response(int status, String body) {
        static Response ok(String body) {
            return new Response(200, body);
        }
    }

    @FunctionalInterface
    private interface Responder {
        Response handle(String path, String query);
    }

    private static class StubRegistry extends EnvironmentRegistry {
        private final Map<String, K8s> values = new LinkedHashMap<>();

        StubRegistry(K8s k8s) {
            super(null);
            values.put(ENV, k8s);
        }

        @Override
        public K8s k8s(String environment) {
            K8s k8s = values.get(environment);
            if (k8s == null) {
                throw new IllegalArgumentException("环境不存在: " + environment);
            }
            return k8s;
        }

        @Override
        public K8s k8sOrNull(String environment) {
            return values.get(environment);
        }

        @Override
        public com.md.agentplatform.server.config.EnvironmentProperties.Rancher rancherOrNull(String environment) {
            return null;
        }
    }

    private static class RancherStubRegistry extends EnvironmentRegistry {
        private final Rancher rancher;

        RancherStubRegistry(Rancher rancher) {
            super(null);
            this.rancher = rancher;
        }

        @Override
        public K8s k8sOrNull(String environment) {
            return null;
        }

        @Override
        public Rancher rancherOrNull(String environment) {
            return ENV.equals(environment) ? rancher : null;
        }
    }
}

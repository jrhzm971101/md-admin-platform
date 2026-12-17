package com.md.agentplatform.server.tool.container.image;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.md.agentplatform.server.config.EnvironmentProperties.K8s;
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
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class KubernetesImageClientTest {

    private static final String ENV = "cameroon-uat";
    private static final String TOKEN = "unit-test-only-k8s-token";
    private static final ObjectMapper JSON = new ObjectMapper();

    private HttpServer server;
    private final List<Captured> requests = new ArrayList<>();
    private final AtomicInteger gets = new AtomicInteger();
    private volatile String currentBody;
    private volatile int patchStatus;
    private volatile String patchFailure;
    private volatile boolean cronJob;
    private KubernetesImageClient client;

    @BeforeEach
    void setUp() throws IOException {
        currentBody = deployment("rv-1", "risk-web", "harbor.example.com/mtn/mindigital-risk-web:old-1");
        patchStatus = 200;
        patchFailure = "";
        cronJob = false;
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/", this::handle);
        server.start();

        K8s k8s = new K8s();
        k8s.setUrl("http://127.0.0.1:" + server.getAddress().getPort() + "/kubernetes/global/");
        k8s.setNamespace("cmr-uat");
        k8s.setToken(TOKEN);
        PlatformRuntimeProperties runtime = new PlatformRuntimeProperties();
        client = new KubernetesImageClient(new StubRegistry(k8s), runtime);
    }

    @AfterEach
    void tearDown() {
        server.stop(0);
    }

    @Test
    void strategicPatchOnlyNamesTargetContainerAndVerifiesWithFreshGet() throws Exception {
        KubernetesImageClient.UpdateResult result = client.updateImageTag(
                ENV, ImageWorkload.DEPLOYMENT, "risk-web", null,
                "mindigital-risk-web", "135");

        assertTrue(result.changed());
        assertEquals("harbor.example.com/mtn/mindigital-risk-web:old-1", result.previousImage());
        assertEquals("harbor.example.com/mtn/mindigital-risk-web:135", result.image());
        assertEquals(3, requests.size());
        Captured get = requests.get(0);
        Captured patch = requests.get(1);
        Captured verify = requests.get(2);

        assertEquals("GET", get.method());
        assertEquals("/kubernetes/global/apis/apps/v1/namespaces/cmr-uat/deployments/risk-web", get.path());
        assertEquals("Bearer " + TOKEN, get.authorization());
        assertEquals("PATCH", patch.method());
        assertEquals("application/strategic-merge-patch+json", patch.contentType());
        assertEquals("/kubernetes/global/apis/apps/v1/namespaces/cmr-uat/deployments/risk-web", patch.path());
        JsonNode sent = JSON.readTree(patch.body());
        assertEquals("rv-1", sent.path("metadata").path("resourceVersion").asText());
        JsonNode containers = sent.path("spec").path("template").path("spec").path("containers");
        assertEquals(1, containers.size(), "patch 只携带目标容器的 name/image，不覆盖完整容器列表");
        assertEquals("risk-web", containers.get(0).path("name").asText());
        assertEquals("harbor.example.com/mtn/mindigital-risk-web:135",
                containers.get(0).path("image").asText());
        assertFalse(containers.get(0).has("env"));
        assertEquals("GET", verify.method(), "PATCH 回包成功还不够，必须再 GET 复查");
        assertEquals(2, gets.get());
    }

    @Test
    void multipleContainersRequireExplicitNameBeforeAnyWrite() {
        currentBody = """
                {"metadata":{"resourceVersion":"rv-1"},"spec":{"template":{"spec":{"containers":[
                {"name":"risk-web","image":"harbor.example.com/mtn/mindigital-risk-web:old"},
                {"name":"sidecar","image":"harbor.example.com/mtn/sidecar:1"}]}}}}
                """;

        ImageToolException error = assertThrows(ImageToolException.class,
                () -> client.updateImageTag(ENV, ImageWorkload.DEPLOYMENT, "risk-web", null,
                        "mindigital-risk-web", "135"));

        assertTrue(error.getMessage().contains("必须指定 container"), error.getMessage());
        assertTrue(error.getMessage().contains("sidecar"));
        assertEquals(1, requests.size());
    }

    @Test
    void selectedRegistryRepositoryMustMatchCurrentImageRepository() {
        ImageToolException error = assertThrows(ImageToolException.class,
                () -> client.updateImageTag(ENV, ImageWorkload.DEPLOYMENT, "risk-web", null,
                        "another-repository", "135"));

        assertTrue(error.getMessage().contains("与所选仓库 another-repository 不一致"));
        assertEquals(1, requests.size());
    }

    @Test
    void alreadyAtRequestedTagIsNoOpWithoutPatch() {
        currentBody = deployment("rv-1", "risk-web", "harbor.example.com/mtn/mindigital-risk-web:135");

        KubernetesImageClient.UpdateResult result = client.updateImageTag(
                ENV, ImageWorkload.DEPLOYMENT, "risk-web", null, "mindigital-risk-web", "135");

        assertFalse(result.changed());
        assertEquals(1, requests.size());
    }

    @Test
    void concurrentModificationReturnsConflictAndIsNotRetriedOrOverwritten() {
        patchStatus = 409;
        patchFailure = "{\"kind\":\"Status\",\"message\":\"the object has been modified\"}";

        ImageToolException error = assertThrows(ImageToolException.class,
                () -> client.updateImageTag(ENV, ImageWorkload.DEPLOYMENT, "risk-web", null,
                        "mindigital-risk-web", "135"));

        assertTrue(error.getMessage().contains("HTTP 409"), error.getMessage());
        assertTrue(error.getMessage().contains("本次未覆盖"), error.getMessage());
        assertEquals(2, requests.size(), "GET + 一次 PATCH；冲突后不自动重试覆盖");
        assertEquals(1, gets.get());
    }

    @Test
    void imageParsingPreservesRegistryPortAndHandlesDigest() {
        KubernetesImageClient.ParsedImage first =
                KubernetesImageClient.parseImage("registry.example.com:5000/mtn/app:old-1");
        KubernetesImageClient.ParsedImage second =
                KubernetesImageClient.parseImage("registry.example.com/mtn/app@sha256:abcdef");

        assertEquals("registry.example.com:5000/mtn/app", first.repositoryBase());
        assertEquals("old-1", first.tag());
        assertEquals("registry.example.com/mtn/app", second.repositoryBase());
        assertEquals("", second.tag());
    }

    @Test
    void cronJobPatchesNestedJobTemplateAndVerifiesSamePath() throws Exception {
        cronJob = true;
        currentBody = cronJob("rv-1", "harbor.example.com/mtn/risk-cron:old");

        KubernetesImageClient.UpdateResult result = client.updateImageTag(
                ENV, ImageWorkload.CRONJOB, "risk-cron", "job", "risk-cron", "135");

        assertTrue(result.changed());
        assertEquals("/kubernetes/global/apis/batch/v1/namespaces/cmr-uat/cronjobs/risk-cron",
                requests.get(1).path());
        JsonNode sent = JSON.readTree(requests.get(1).body());
        JsonNode container = sent.path("spec").path("jobTemplate").path("spec")
                .path("template").path("spec").path("containers").get(0);
        assertEquals("job", container.path("name").asText());
        assertEquals("harbor.example.com/mtn/risk-cron:135", container.path("image").asText());
        assertEquals(3, requests.size());
    }

    private void handle(HttpExchange exchange) throws IOException {
        String body = new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8);
        String path = exchange.getRequestURI().getPath();
        requests.add(new Captured(exchange.getRequestMethod(), path,
                exchange.getRequestHeaders().getFirst("Authorization"),
                exchange.getRequestHeaders().getFirst("Content-Type"), body));

        int status = 200;
        String response;
        if ("PATCH".equals(exchange.getRequestMethod())) {
            if (patchStatus != 200) {
                status = patchStatus;
                response = patchFailure;
            } else {
                response = cronJob
                        ? cronJob("rv-2", "harbor.example.com/mtn/risk-cron:" + requestedTag(body))
                        : deployment("rv-2", "risk-web",
                        "harbor.example.com/mtn/mindigital-risk-web:" + requestedTag(body));
            }
        } else {
            gets.incrementAndGet();
            response = requests.stream().anyMatch(item -> "PATCH".equals(item.method()))
                    ? (cronJob
                    ? cronJob("rv-2", "harbor.example.com/mtn/risk-cron:135")
                    : deployment("rv-2", "risk-web", "harbor.example.com/mtn/mindigital-risk-web:135"))
                    : currentBody;
        }
        byte[] bytes = response.getBytes(StandardCharsets.UTF_8);
        exchange.getResponseHeaders().add("Content-Type", "application/json");
        exchange.sendResponseHeaders(status, bytes.length);
        try (OutputStream out = exchange.getResponseBody()) {
            out.write(bytes);
        }
    }

    private static String requestedTag(String patchBody) {
        try {
            String image = JSON.readTree(patchBody).path("spec").path("template").path("spec")
                    .path("containers").get(0).path("image").asText();
            return image.substring(image.lastIndexOf(':') + 1);
        } catch (Exception e) {
            return "135";
        }
    }

    private static String deployment(String resourceVersion, String container, String image) {
        return """
                {"apiVersion":"apps/v1","kind":"Deployment","metadata":{"name":"risk-web","resourceVersion":"%s"},
                "spec":{"template":{"spec":{"containers":[{"name":"%s","image":"%s","env":[{"name":"A","value":"B"}]}]}}}}
                """.formatted(resourceVersion, container, image);
    }

    private static String cronJob(String resourceVersion, String image) {
        return """
                {"apiVersion":"batch/v1","kind":"CronJob","metadata":{"name":"risk-cron","resourceVersion":"%s"},
                "spec":{"jobTemplate":{"spec":{"template":{"spec":{"containers":[
                {"name":"job","image":"%s"}]}}}}}}
                """.formatted(resourceVersion, image);
    }

    private record Captured(String method, String path, String authorization,
                            String contentType, String body) {
    }

    private static class StubRegistry extends EnvironmentRegistry {
        private final K8s k8s;

        StubRegistry(K8s k8s) {
            super(null);
            this.k8s = k8s;
        }

        @Override
        public K8s k8s(String environment) {
            if (!ENV.equals(environment)) {
                throw new IllegalArgumentException("环境不存在: " + environment);
            }
            return k8s;
        }
    }
}

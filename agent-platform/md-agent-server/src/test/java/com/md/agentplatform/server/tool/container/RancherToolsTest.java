package com.md.agentplatform.server.tool.container;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.md.agentplatform.server.config.EnvironmentProperties.Rancher;
import com.md.agentplatform.server.config.EnvironmentRegistry;
import com.md.agentplatform.server.config.PlatformRuntimeProperties;
import com.md.agentplatform.server.tool.container.image.ImageToolException;
import com.md.agentplatform.server.tool.container.image.ImageWorkload;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import io.agentscope.core.model.ToolSchema;
import io.agentscope.core.tool.Toolkit;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.http.client.JdkClientHttpRequestFactory;
import org.springframework.web.client.RestTemplate;

import java.io.IOException;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Base64;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class RancherToolsTest {

    private static final String ENV = "cameroon-test";
    private static final String TOKEN = "token-unit-test:unit-test-secret";
    private static final String CLUSTER = "local";
    private static final String NAMESPACE = "mtn-cdi-test";
    private static final ObjectMapper JSON = new ObjectMapper();

    private HttpServer server;
    private final List<Captured> requests = new ArrayList<>();
    private volatile Responder responder;
    private RancherClient client;
    private RancherImageClient imageClient;

    @BeforeEach
    void setUp() throws IOException {
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/", this::handle);
        server.start();

        Rancher rancher = new Rancher();
        rancher.setUrl("http://127.0.0.1:" + server.getAddress().getPort() + "/");
        rancher.setToken(TOKEN);
        rancher.setClusterId(CLUSTER);
        rancher.setNamespace(NAMESPACE);
        PlatformRuntimeProperties runtime = new PlatformRuntimeProperties();
        client = new RancherClient(new StubRegistry(rancher), runtime,
                new RestTemplate(new JdkClientHttpRequestFactory()));
        imageClient = new RancherImageClient(client);
    }

    @AfterEach
    void tearDown() {
        server.stop(0);
    }

    @Test
    void readOnlyToolsUseRancherClusterProxyAndBasicAuth() {
        responder = request -> switch (request.path()) {
            case "/k8s/clusters/local/apis/apps/v1/namespaces/mtn-cdi-test/deployments" ->
                    Response.json("""
                            {"items":[{"metadata":{"name":"risk-web","namespace":"mtn-cdi-test"},
                            "spec":{"replicas":1,"template":{"spec":{"containers":[
                            {"name":"api","image":"harbor.example.com/mtn/risk-web:135"}]}}},
                            "status":{"readyReplicas":1,"availableReplicas":1,"updatedReplicas":1}}]}
                            """);
            case "/k8s/clusters/local/api/v1/namespaces/mtn-cdi-test/pods" ->
                    Response.json("""
                            {"items":[{"metadata":{"name":"risk-web-7d9f"},
                            "spec":{"nodeName":"node-1"},"status":{"phase":"Running",
                            "podIP":"10.0.0.8","containerStatuses":[
                            {"name":"api","ready":true,"restartCount":1}]}}]}
                            """);
            case "/k8s/clusters/local/api/v1/namespaces/mtn-cdi-test/pods/risk-web-7d9f/log" ->
                    new Response(200, "plain-log-line\n", "text/plain");
            default -> new Response(404, "{\"kind\":\"Status\",\"message\":\"not found\"}",
                    "application/json");
        };

        RancherGetComputeComponentList list = new RancherGetComputeComponentList(client);
        RancherGetComponentDetail detail = new RancherGetComponentDetail(client);
        RancherGetComponentPods pods = new RancherGetComponentPods(client);
        RancherGetPodLogs logs = new RancherGetPodLogs(client);

        String listText = list.listComputeComponents(ENV, null, null, null);
        String detailText = detail.getComponentDetail(ENV, null, "risk-web", "deployment");
        String podsText = pods.listPodsByComponent(ENV, null, "risk-web", null);
        String logsText = logs.getPodLogs(ENV, null, "risk-web-7d9f", "api", "50", "true");

        assertTrue(listText.contains("[rancher-get-compute-component-list] 共 1 个 Deployment"));
        assertTrue(listText.contains("api: harbor.example.com/mtn/risk-web:135"));
        assertTrue(detailText.contains("[rancher-get-component-detail] 组件 risk-web"));
        assertTrue(podsText.contains("IP: 10.0.0.8"));
        assertTrue(podsText.contains("重启 1"));
        assertTrue(logsText.contains("[rancher-get-pod-logs] risk-web-7d9f (api) 日志:\nplain-log-line"));

        assertEquals(4, requests.size());
        Captured listRequest = requests.get(0);
        assertEquals("GET", listRequest.method());
        assertEquals("/k8s/clusters/local/apis/apps/v1/namespaces/mtn-cdi-test/deployments",
                listRequest.path());
        assertEquals("limit=20", listRequest.query());
        assertEquals(expectedBasic(), listRequest.authorization());
        assertEquals("*/*", listRequest.accept(), "日志子资源不接受 text/plain 专用 Accept");
        assertEquals("/k8s/clusters/local/apis/apps/v1/namespaces/mtn-cdi-test/deployments",
                requests.get(1).path());
        assertTrue(requests.get(1).query().contains("fieldSelector=metadata.name%3Drisk-web"));
        assertEquals("/k8s/clusters/local/api/v1/namespaces/mtn-cdi-test/pods",
                requests.get(2).path());
        assertTrue(requests.get(2).query().contains("labelSelector=app%3Drisk-web"));
        assertEquals("/k8s/clusters/local/api/v1/namespaces/mtn-cdi-test/pods/risk-web-7d9f/log",
                requests.get(3).path());
        assertEquals("tailLines=50&timestamps=true&container=api", requests.get(3).query());
        assertTrue(requests.stream().noneMatch(item -> item.path().contains("/kubernetes/global")));
        assertFalse(listText.contains(TOKEN));
    }

    @Test
    void podResourceUsesCoreApiV1AndAuthErrorNeverLeaksToken() {
        responder = request -> new Response(401,
                "{\"kind\":\"Status\",\"message\":\"Unauthorized\"}", "application/json");

        String result = new RancherGetComputeComponentList(client)
                .listComputeComponents(ENV, null, "pod", "1");

        assertTrue(result.contains("Rancher 鉴权失败（HTTP 401）"), result);
        assertTrue(result.contains("rancher.token"), result);
        assertFalse(result.contains(TOKEN));
        assertEquals("/k8s/clusters/local/api/v1/namespaces/mtn-cdi-test/pods",
                requests.get(0).path());
    }

    @Test
    void rejectsClusterScopedPathBeforeSendingRequest() {
        RancherApiException error = assertThrows(RancherApiException.class,
                () -> client.getJson(ENV, "/api/v1/nodes", Map.of()));

        assertTrue(error.getMessage().contains("rancher.namespace=" + NAMESPACE), error.getMessage());
        assertTrue(requests.isEmpty(), "非 namespace 级路径必须在发出 HTTP 请求前被拦截");
    }

    @Test
    void imageUpdatePatchesThroughRancherAndVerifiesWithFreshGet() throws Exception {
        AtomicInteger reads = new AtomicInteger();
        responder = request -> {
            if ("PATCH".equals(request.method())) {
                return Response.json(deployment("rv-2", "harbor.example.com/mtn/mindigital-risk-web:136"));
            }
            return Response.json(deployment(
                    reads.getAndIncrement() == 0 ? "rv-1" : "rv-2",
                    "harbor.example.com/mtn/mindigital-risk-web:" + (reads.get() <= 1 ? "135" : "136")));
        };

        RancherImageClient.UpdateResult result = imageClient.updateComponentImage(
                ENV, ImageWorkload.DEPLOYMENT, "risk-web", null,
                "harbor.example.com/mtn/mindigital-risk-web:136");

        assertTrue(result.changed());
        assertEquals(CLUSTER, result.clusterId());
        assertEquals(NAMESPACE, result.namespace());
        assertEquals("harbor.example.com/mtn/mindigital-risk-web:135", result.previousImage());
        assertEquals("harbor.example.com/mtn/mindigital-risk-web:136", result.image());
        assertEquals(3, requests.size());
        Captured patch = requests.get(1);
        assertEquals("PATCH", patch.method());
        assertEquals("application/strategic-merge-patch+json", patch.contentType());
        assertEquals("/k8s/clusters/local/apis/apps/v1/namespaces/mtn-cdi-test/deployments/risk-web",
                patch.path());
        JsonNode sent = JSON.readTree(patch.body());
        assertEquals("rv-1", sent.path("metadata").path("resourceVersion").asText());
        JsonNode containers = sent.path("spec").path("template").path("spec").path("containers");
        assertEquals(1, containers.size());
        assertEquals("api", containers.get(0).path("name").asText());
        assertEquals("harbor.example.com/mtn/mindigital-risk-web:136",
                containers.get(0).path("image").asText());
        assertEquals("GET", requests.get(2).method(), "PATCH 后必须重新 GET 核对");
        assertTrue(requests.stream().allMatch(item -> expectedBasic().equals(item.authorization())));
    }

    @Test
    void multiContainerWorkloadIsRejectedBeforeWrite() {
        responder = request -> Response.json("""
                {"metadata":{"name":"risk-web","resourceVersion":"rv-1"},
                "spec":{"template":{"spec":{"containers":[
                {"name":"api","image":"harbor.example.com/mtn/risk-web:135"},
                {"name":"sidecar","image":"harbor.example.com/mtn/sidecar:1"}]}}}}
                """);

        ImageToolException error = assertThrows(ImageToolException.class,
                () -> imageClient.updateComponentImage(ENV, ImageWorkload.DEPLOYMENT, "risk-web", null,
                        "harbor.example.com/mtn/mindigital-risk-web:136"));

        assertTrue(error.getMessage().contains("必须指定 container"), error.getMessage());
        assertEquals(1, requests.size());
        assertEquals("GET", requests.get(0).method());
    }

    @Test
    void alreadyAtRequestedTagIsNoOpWithoutPatch() {
        responder = request -> Response.json(
                deployment("rv-1", "harbor.example.com/mtn/mindigital-risk-web:136"));

        RancherImageClient.UpdateResult result = imageClient.updateComponentImage(
                ENV, ImageWorkload.DEPLOYMENT, "risk-web", null,
                "harbor.example.com/mtn/mindigital-risk-web:136");

        assertFalse(result.changed());
        assertEquals(1, requests.size(), "镜像已一致时只 GET，不发送 PATCH");
        assertEquals("GET", requests.get(0).method());
    }

    @Test
    void registersFiveRancherToolsAndMarksOnlyUpdateAsWrite() {
        RancherImageClient image = mock(RancherImageClient.class);
        Toolkit toolkit = new Toolkit();
        toolkit.registerTool(new RancherGetComputeComponentList(client));
        toolkit.registerTool(new RancherGetComponentDetail(client));
        toolkit.registerTool(new RancherGetComponentPods(client));
        toolkit.registerTool(new RancherGetPodLogs(client));
        toolkit.registerTool(new RancherUpdateComponentImage(image));

        assertTrue(toolkit.getToolNames().containsAll(Set.of(
                "rancher-get-compute-component-list", "rancher-get-component-detail",
                "rancher-get-component-pods", "rancher-get-pod-logs",
                "rancher-update-component-image")));
        assertTrue(toolkit.getTool("rancher-get-compute-component-list").isReadOnly());
        assertTrue(toolkit.getTool("rancher-get-component-detail").isReadOnly());
        assertTrue(toolkit.getTool("rancher-get-component-pods").isReadOnly());
        assertTrue(toolkit.getTool("rancher-get-pod-logs").isReadOnly());
        assertFalse(toolkit.getTool("rancher-update-component-image").isReadOnly());
        ToolSchema schema = toolkit.getToolSchemas().stream()
                .filter(item -> "rancher-update-component-image".equals(item.getName()))
                .findFirst().orElseThrow();
        @SuppressWarnings("unchecked")
        Map<String, Object> parameters = (Map<String, Object>) schema.getParameters();
        @SuppressWarnings("unchecked")
        List<String> required = (List<String>) parameters.get("required");
        assertEquals(Set.of("environment", "component", "image"),
                Set.copyOf(required));
    }

    @Test
    void updateToolUsesCicdImageDirectlyWithoutCmrValidation() throws Exception {
        RancherImageClient image = mock(RancherImageClient.class);
        when(image.updateComponentImage(ENV, ImageWorkload.DEPLOYMENT, "risk-web", null,
                "registry.example.com/cicd/risk-web:136"))
                .thenReturn(new RancherImageClient.UpdateResult(
                        ENV, CLUSTER, "deployment", NAMESPACE, "risk-web", "api",
                        "harbor.example.com/mtn/risk-web:135",
                        "registry.example.com/cicd/risk-web:136", true, "rv-1"));

        JsonNode result = JSON.readTree(new RancherUpdateComponentImage(image).update(
                ENV, null, "risk-web", "registry.example.com/cicd/risk-web:136", null, null));

        assertTrue(result.path("success").asBoolean(), result.toString());
        assertEquals("rancher", result.path("provider").asText());
        assertEquals(CLUSTER, result.path("clusterId").asText());
        assertEquals(NAMESPACE, result.path("namespace").asText());
        assertEquals("cicd", result.path("imageSource").asText());
        assertTrue(result.path("changed").asBoolean());
        assertEquals("registry.example.com/cicd/risk-web:136", result.path("image").asText());
        assertTrue(result.path("artifactValidated").isMissingNode(),
                "Rancher 与 CMR 隔离，不应再返回 CMR 制品校验字段");

        when(image.updateComponentImage(ENV, ImageWorkload.DEPLOYMENT, "risk-web", null,
                "not-a-full-image"))
                .thenThrow(new ImageToolException("image 必须包含 tag 或 sha256 digest"));
        JsonNode failed = JSON.readTree(new RancherUpdateComponentImage(image).update(
                ENV, null, "risk-web", "not-a-full-image", null, null));
        assertFalse(failed.path("success").asBoolean());
        assertTrue(failed.path("error").asText().contains("tag 或 sha256 digest"),
                failed.path("error").asText());
        verify(image).updateComponentImage(ENV, ImageWorkload.DEPLOYMENT, "risk-web", null,
                "registry.example.com/cicd/risk-web:136");
    }

    private void handle(HttpExchange exchange) throws IOException {
        String body = new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8);
        Captured captured = new Captured(exchange.getRequestMethod(),
                exchange.getRequestURI().getRawPath(), exchange.getRequestURI().getRawQuery(),
                exchange.getRequestHeaders().getFirst("Authorization"),
                exchange.getRequestHeaders().getFirst("Accept"),
                exchange.getRequestHeaders().getFirst("Content-Type"), body);
        requests.add(captured);
        Response response = responder.handle(captured);
        byte[] bytes = response.body().getBytes(StandardCharsets.UTF_8);
        exchange.getResponseHeaders().add("Content-Type", response.contentType() + "; charset=utf-8");
        exchange.sendResponseHeaders(response.status(), bytes.length);
        try (OutputStream out = exchange.getResponseBody()) {
            out.write(bytes);
        }
    }

    private static String deployment(String resourceVersion, String image) {
        return """
                {"apiVersion":"apps/v1","kind":"Deployment",
                "metadata":{"name":"risk-web","namespace":"mtn-cdi-test","resourceVersion":"%s"},
                "spec":{"template":{"spec":{"containers":[
                {"name":"api","image":"%s","env":[{"name":"A","value":"B"}]}]}}}}
                """.formatted(resourceVersion, image);
    }

    private static String expectedBasic() {
        return "Basic " + Base64.getEncoder().encodeToString(TOKEN.getBytes(StandardCharsets.UTF_8));
    }

    private record Captured(String method, String path, String query,
                            String authorization, String accept, String contentType, String body) {
    }

    private record Response(int status, String body, String contentType) {
        static Response json(String body) {
            return new Response(200, body, "application/json");
        }
    }

    @FunctionalInterface
    private interface Responder {
        Response handle(Captured request);
    }

    private static class StubRegistry extends EnvironmentRegistry {
        private final Rancher rancher;

        StubRegistry(Rancher rancher) {
            super(null);
            this.rancher = rancher;
        }

        @Override
        public Rancher rancher(String environment) {
            if (!ENV.equals(environment)) {
                throw new IllegalArgumentException("环境不存在: " + environment);
            }
            return rancher;
        }
    }
}

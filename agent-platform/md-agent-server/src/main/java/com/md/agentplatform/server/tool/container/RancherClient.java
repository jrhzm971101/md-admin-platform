package com.md.agentplatform.server.tool.container;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.md.agentplatform.server.config.EnvironmentProperties.Rancher;
import com.md.agentplatform.server.config.EnvironmentRegistry;
import com.md.agentplatform.server.config.PlatformRuntimeProperties;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpEntity;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.http.client.JdkClientHttpRequestFactory;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestClientResponseException;
import org.springframework.web.client.ResourceAccessException;
import org.springframework.web.client.RestTemplate;

import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Rancher 集群代理客户端。
 *
 * <p>只从环境目录的 {@code rancher} 分组读取 url/token/clusterId/namespace，并把请求发送到
 * {@code /k8s/clusters/{clusterId}/...}。它不复用 Portal 的 {@code k8s} 分组，也不自动在两种
 * 供应商之间切换，确保测试环境与 UAT/生产环境的调用边界清晰。
 */
@Component
class RancherClient {

    private static final ObjectMapper JSON = new ObjectMapper();
    private static final MediaType STRATEGIC_MERGE_PATCH =
            MediaType.parseMediaType("application/strategic-merge-patch+json");

    private final EnvironmentRegistry environmentRegistry;
    private final PlatformRuntimeProperties runtimeProperties;
    private final RestTemplate restTemplate;

    @Autowired
    RancherClient(EnvironmentRegistry environmentRegistry, PlatformRuntimeProperties runtimeProperties) {
        this(environmentRegistry, runtimeProperties, buildRestTemplate(runtimeProperties));
    }

    RancherClient(EnvironmentRegistry environmentRegistry, PlatformRuntimeProperties runtimeProperties,
                  RestTemplate restTemplate) {
        this.environmentRegistry = environmentRegistry;
        this.runtimeProperties = runtimeProperties;
        this.restTemplate = restTemplate;
    }

    JsonNode getJson(String environment, String k8sPath, Map<String, String> query) {
        String body = exchange(environment, k8sPath, query, HttpMethod.GET, null);
        if (body == null || body.isBlank()) {
            throw new RancherApiException("Rancher 返回空响应");
        }
        try {
            JsonNode root = JSON.readTree(body);
            if ("Status".equals(root.path("kind").asText())) {
                throw new RancherApiException("Rancher Kubernetes API 错误：" + root.path("message").asText());
            }
            return root;
        } catch (RancherApiException e) {
            throw e;
        } catch (Exception e) {
            throw new RancherApiException("Rancher 响应无法解析：" + safeMessage(e), e);
        }
    }

    String getText(String environment, String k8sPath, Map<String, String> query) {
        return exchange(environment, k8sPath, query, HttpMethod.GET, null);
    }

    JsonNode patchJson(String environment, String k8sPath, JsonNode body) {
        String response = exchange(environment, k8sPath, Map.of(), HttpMethod.PATCH, body);
        if (response == null || response.isBlank()) {
            throw new RancherApiException("Rancher 镜像更新返回空响应");
        }
        try {
            return JSON.readTree(response);
        } catch (Exception e) {
            throw new RancherApiException("Rancher 更新响应无法解析：" + safeMessage(e), e);
        }
    }

    String namespace(String environment) {
        return cluster(environment).namespace();
    }

    String clusterId(String environment) {
        return cluster(environment).clusterId();
    }

    private String exchange(String environment, String k8sPath, Map<String, String> query,
                            HttpMethod method, JsonNode body) {
        ClusterConfig cluster = cluster(environment);
        requireNamespaced(cluster, k8sPath);
        URI uri = uri(cluster, k8sPath, query);
        HttpHeaders headers = new HttpHeaders();
        headers.set(HttpHeaders.AUTHORIZATION, "Basic " + Base64.getEncoder().encodeToString(
                cluster.token().getBytes(StandardCharsets.UTF_8)));
        // K8s/Rancher 的 JSON、PATCH 与 /log 子资源内容协商不同；*/* 让各端点按自身默认格式返回。
        headers.setAccept(List.of(MediaType.ALL));
        HttpEntity<String> entity;
        if (body == null) {
            entity = new HttpEntity<>(headers);
        } else {
            headers.setContentType(STRATEGIC_MERGE_PATCH);
            entity = new HttpEntity<>(body.toString(), headers);
        }
        try {
            ResponseEntity<String> response = restTemplate.exchange(
                    uri, method, entity, String.class);
            if (!response.getStatusCode().is2xxSuccessful()) {
                throw new RancherApiException("Rancher 请求失败（HTTP "
                        + response.getStatusCode().value() + "）");
            }
            return response.getBody() == null ? "" : response.getBody();
        } catch (RestClientResponseException e) {
            throw httpError(e, method);
        } catch (ResourceAccessException e) {
            throw new RancherApiException("无法连接 Rancher API：" + safeMessage(e), e);
        }
    }

    private RancherApiException httpError(RestClientResponseException error, HttpMethod method) {
        int status = error.getStatusCode().value();
        String reason;
        if (status == 401) {
            reason = "Rancher 鉴权失败（HTTP 401），请检查环境 rancher.token";
        } else if (status == 403) {
            reason = "Rancher 拒绝访问（HTTP 403），请检查 rancher.token 对 clusterId/namespace 的权限";
        } else if (status == 404) {
            reason = "目标资源不存在或 clusterId/namespace 不匹配（HTTP 404）";
        } else if (status == 409) {
            reason = "资源在读取后已被其他操作修改（HTTP 409），本次未覆盖，请重新读取后再更新";
        } else {
            reason = ("PATCH".equals(method.name()) ? "Rancher 更新失败" : "Rancher 查询失败")
                    + "（HTTP " + status + "）";
        }
        String body = error.getResponseBodyAsString();
        if (body != null && !body.isBlank()) {
            String detail = kubeMessage(body);
            int max = runtimeProperties.getTools().getRancher().getMaxErrorBodyChars();
            if (detail.length() > max) {
                detail = detail.substring(0, max) + "…";
            }
            if (!detail.isBlank()) {
                reason += "：" + detail;
            }
        }
        return new RancherApiException(reason, error);
    }

    private static String kubeMessage(String body) {
        try {
            JsonNode root = JSON.readTree(body);
            String message = root.path("message").asText("");
            if (!message.isBlank()) {
                return message.replaceAll("\\s+", " ").trim();
            }
        } catch (Exception ignore) {
            // 非 JSON 网关错误按文本摘要返回。
        }
        return body.replaceAll("\\s+", " ").trim();
    }

    private ClusterConfig cluster(String environment) {
        if (environment == null || environment.isBlank()) {
            throw new RancherApiException("environment 必填");
        }
        Rancher rancher;
        try {
            rancher = environmentRegistry.rancher(environment.trim());
        } catch (RuntimeException e) {
            throw new RancherApiException(safeMessage(e), e);
        }
        String url = required(rancher.getUrl(), "rancher.url");
        while (url.endsWith("/")) {
            url = url.substring(0, url.length() - 1);
        }
        String token = required(rancher.getToken(), "rancher.token");
        String clusterId = required(rancher.getClusterId(), "rancher.clusterId");
        String namespace = required(rancher.getNamespace(), "rancher.namespace");
        return new ClusterConfig(url, token, clusterId, namespace);
    }

    private static URI uri(ClusterConfig cluster, String k8sPath, Map<String, String> query) {
        if (k8sPath == null || !k8sPath.startsWith("/")) {
            throw new IllegalArgumentException("Kubernetes path 必须以 / 开头");
        }
        StringBuilder raw = new StringBuilder(cluster.url())
                .append("/k8s/clusters/").append(segment(cluster.clusterId()))
                .append(k8sPath);
        Map<String, String> params = query == null ? Map.of() : new LinkedHashMap<>(query);
        if (!params.isEmpty()) {
            raw.append('?');
            boolean first = true;
            for (Map.Entry<String, String> entry : params.entrySet()) {
                if (!first) {
                    raw.append('&');
                }
                first = false;
                raw.append(segment(entry.getKey())).append('=').append(segment(entry.getValue()));
            }
        }
        return URI.create(raw.toString());
    }

    /**
     * 同一个 Rancher 被多个环境共享，环境之间只有 namespace 边界。客户端在发请求前强制所有
     * Kubernetes path 落在当前环境绑定的 rancher.namespace 下，禁止借集群级接口绕过隔离。
     */
    private static void requireNamespaced(ClusterConfig cluster, String k8sPath) {
        String marker = "/namespaces/" + segment(cluster.namespace()) + "/";
        if (k8sPath == null || !k8sPath.contains(marker)) {
            throw new RancherApiException("Rancher 请求必须限定在环境绑定的 rancher.namespace="
                    + cluster.namespace() + " 下，已拒绝非命名空间级路径");
        }
    }

    static String segment(String value) {
        return URLEncoder.encode(value == null ? "" : value.trim(), StandardCharsets.UTF_8)
                .replace("+", "%20");
    }

    private static String required(String value, String key) {
        if (value == null || value.isBlank()) {
            throw new RancherApiException("环境缺少必填配置：" + key);
        }
        return value.trim();
    }

    static String safeMessage(Throwable error) {
        Throwable current = error;
        while (current.getCause() != null && current.getCause() != current) {
            current = current.getCause();
        }
        String message = current.getMessage();
        return message == null || message.isBlank()
                ? current.getClass().getSimpleName() : message;
    }

    /** 工具返回给模型的错误文本；保留 RancherClient 生成的用户可读映射，不拆出底层传输异常。 */
    static String errorMessage(Throwable error) {
        if (error == null) {
            return "未知错误";
        }
        String message = error.getMessage();
        return message == null || message.isBlank()
                ? error.getClass().getSimpleName() : message;
    }

    private static RestTemplate buildRestTemplate(PlatformRuntimeProperties runtimeProperties) {
        int timeout = runtimeProperties.getTools().getRancher().getTimeoutMs();
        HttpClient httpClient = HttpClient.newBuilder()
                .connectTimeout(Duration.ofMillis(timeout))
                .build();
        JdkClientHttpRequestFactory factory = new JdkClientHttpRequestFactory(httpClient);
        factory.setReadTimeout(Duration.ofMillis(timeout));
        return new RestTemplate(factory);
    }

    private record ClusterConfig(String url, String token, String clusterId, String namespace) {
    }
}

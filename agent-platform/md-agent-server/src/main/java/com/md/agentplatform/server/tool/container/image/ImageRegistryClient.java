package com.md.agentplatform.server.tool.container.image;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.md.agentplatform.server.config.EnvironmentProperties.K8s;
import com.md.agentplatform.server.config.EnvironmentProperties.Rancher;
import com.md.agentplatform.server.config.EnvironmentRegistry;
import com.md.agentplatform.server.config.PlatformRuntimeProperties;
import com.md.agentplatform.server.config.PlatformRuntimeProperties.ImageRegistry;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpEntity;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.http.client.JdkClientHttpRequestFactory;
import org.springframework.stereotype.Component;
import org.springframework.web.client.HttpStatusCodeException;
import org.springframework.web.client.ResourceAccessException;
import org.springframework.web.client.RestTemplate;

import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * CMR Integration API 的只读镜像仓库客户端。
 *
 * <p>这是 CMR 自身的 Integration API，与集群访问供应商无关。地址、CMR namespace、integration
 * 与 Bearer token 按 environment 解析：优先使用配置完整的 k8s 分组以兼容 Portal，其次使用
 * rancher 分组以支持测试环境。token 只进入 Authorization 请求头，不进入返回值、异常或日志。
 */
@Component
public class ImageRegistryClient {

    private static final ObjectMapper JSON = new ObjectMapper();
    private static final String INTEGRATION_LABEL = "integrations.katanomi.dev/integration";

    private final EnvironmentRegistry environmentRegistry;
    private final PlatformRuntimeProperties runtimeProperties;
    private final RestTemplate restTemplate;

    @Autowired
    public ImageRegistryClient(EnvironmentRegistry environmentRegistry,
                               PlatformRuntimeProperties runtimeProperties) {
        this(environmentRegistry, runtimeProperties, buildRestTemplate(runtimeProperties));
    }

    ImageRegistryClient(EnvironmentRegistry environmentRegistry,
                        PlatformRuntimeProperties runtimeProperties,
                        RestTemplate restTemplate) {
        this.environmentRegistry = environmentRegistry;
        this.runtimeProperties = runtimeProperties;
        this.restTemplate = restTemplate;
    }

    public Page<ImageProject> listProjects(String environment, int page) {
        RegistryConfig config = config(environment);
        JsonNode root = get(config, "/projects?includeType=ImageRegistry", page);
        List<ImageProject> items = new ArrayList<>();
        for (JsonNode item : root.path("items")) {
            Map<String, String> labels = labels(item);
            String integration = firstNonBlank(
                    labels.get(INTEGRATION_LABEL),
                    text(item, "spec", "integrationRef", "name"),
                    config.integration());
            items.add(new ImageProject(
                    text(item, "metadata", "name"),
                    integration,
                    firstNonBlank(text(item, "spec", "address", "url"),
                            text(item, "spec", "properties", "address", "url")),
                    labels));
        }
        return page(root, items, page);
    }

    public Page<ImageRepository> listRepositories(String environment, String project, int page) {
        RegistryConfig config = config(environment);
        String path = "/integrations/" + segment(config.integration())
                + "/projects/" + segment(project) + "/repositories";
        JsonNode root = get(config, path, page);
        List<ImageRepository> items = new ArrayList<>();
        for (JsonNode item : root.path("items")) {
            Map<String, String> labels = labels(item);
            items.add(new ImageRepository(
                    text(item, "metadata", "name"),
                    firstNonBlank(text(item, "spec", "project", "name"),
                            labels.get("integrations.katanomi.dev/project"),
                            project.trim()),
                    firstNonBlank(labels.get(INTEGRATION_LABEL), config.integration()),
                    firstNonBlank(text(item, "spec", "address", "url"),
                            text(item, "spec", "properties", "address", "url"))));
        }
        return page(root, items, page);
    }

    public Page<ImageArtifact> listArtifacts(String environment, String project,
                                              String repository, int page) {
        RegistryConfig config = config(environment);
        JsonNode root = get(config, artifactsPath(config, project, repository), page);
        List<ImageArtifact> items = new ArrayList<>();
        for (JsonNode item : root.path("items")) {
            items.add(artifact(item));
        }
        return page(root, items, page);
    }

    /**
     * 写镜像前独立校验 tag 确实属于所选仓库。只扫描有上限的页数，找不到就中止更新。
     */
    public ImageArtifact requireArtifact(String environment, String project,
                                         String repository, String tag) {
        RegistryConfig config = config(environment);
        int pageSize = runtimeProperties.getTools().getImageRegistry().getPageSize();
        int maxPages = runtimeProperties.getTools().getImageRegistry().getMaxPages();
        for (int page = 1; page <= maxPages; page++) {
            JsonNode root = get(config, artifactsPath(config, project, repository), page);
            for (JsonNode item : root.path("items")) {
                ImageArtifact artifact = artifact(item);
                if (artifact.tags().contains(tag)) {
                    return artifact;
                }
            }
            Page<ImageArtifact> current = page(root, List.of(), page);
            if (!current.hasMore()) {
                break;
            }
            if (page == maxPages) {
                throw new ImageToolException("在前 " + maxPages * pageSize
                        + " 个制品中未找到 tag=" + tag
                        + "；制品总数较多，请先在页面确认或调整 tools.image-registry.max-pages");
            }
        }
        throw new ImageToolException("仓库 " + project.trim() + "/" + repository.trim()
                + " 中不存在制品 tag=" + tag);
    }

    private JsonNode get(RegistryConfig config, String path, int page) {
        ImageRegistry settings = runtimeProperties.getTools().getImageRegistry();
        URI uri = URI.create(config.apiBase() + "/" + segment(config.namespace())
                + path + (path.contains("?") ? "&" : "?")
                + "itemsPerPage=" + settings.getPageSize() + "&page=" + page);
        HttpHeaders headers = new HttpHeaders();
        headers.setBearerAuth(config.token());
        headers.setAccept(List.of(MediaType.APPLICATION_JSON));
        try {
            ResponseEntity<String> response = restTemplate.exchange(
                    uri, HttpMethod.GET, new HttpEntity<>(headers), String.class);
            if (!response.getStatusCode().is2xxSuccessful() || response.getBody() == null
                    || response.getBody().isBlank()) {
                throw new ImageToolException("CMR Integration API 返回空响应或非 2xx 状态");
            }
            return JSON.readTree(response.getBody());
        } catch (HttpStatusCodeException e) {
            throw new ImageToolException(httpError(e, config), e);
        } catch (ResourceAccessException e) {
            throw new ImageToolException("无法连接 CMR Integration API："
                    + safeMessage(e), e);
        } catch (ImageToolException e) {
            throw e;
        } catch (Exception e) {
            throw new ImageToolException("CMR Integration API 返回无法解析：" + safeMessage(e), e);
        }
    }

    private String httpError(HttpStatusCodeException error, RegistryConfig config) {
        int status = error.getStatusCode().value();
        String reason;
        if (status == 401) {
            reason = "鉴权失败（HTTP 401），请检查环境 " + config.tokenKey() + " 是否有效或已过期";
        } else if (status == 403) {
            reason = "无权访问（HTTP 403），请检查该环境账号的镜像仓库权限";
        } else if (status == 404) {
            reason = "CMR 资源不存在（HTTP 404），请检查项目、仓库和环境镜像配置";
        } else {
            reason = "CMR Integration API 请求失败（HTTP " + status + "）";
        }
        String body = error.getResponseBodyAsString();
        if (body == null || body.isBlank()) {
            return reason;
        }
        int max = runtimeProperties.getTools().getImageRegistry().getMaxErrorBodyChars();
        String summary = body.replaceAll("\\s+", " ").trim();
        if (summary.length() > max) {
            summary = summary.substring(0, max) + "…";
        }
        return reason + "：" + summary;
    }

    private static String artifactsPath(RegistryConfig config, String project, String repository) {
        return "/integrations/" + segment(config.integration())
                + "/projects/" + segment(project)
                + "/repositories/" + segment(repository) + "/artifacts";
    }

    private RegistryConfig config(String environment) {
        if (environment == null || environment.isBlank()) {
            throw new ImageToolException("environment 必填");
        }
        String env = environment.trim();
        K8s k8s = null;
        Rancher rancher = null;
        try {
            k8s = environmentRegistry.k8sOrNull(env);
            rancher = environmentRegistry.rancherOrNull(env);
        } catch (RuntimeException e) {
            throw new ImageToolException(safeMessage(e), e);
        }
        if (k8s != null && hasRegistryConfig(k8s)) {
            return k8sRegistryConfig(k8s);
        }
        if (rancher != null && hasRegistryConfig(rancher)) {
            return rancherRegistryConfig(rancher);
        }
        // 保留旧环境的明确报错，指出缺失的具体 k8s.* 键。
        if (k8s != null) {
            return k8sRegistryConfig(k8s);
        }
        if (rancher != null) {
            return rancherRegistryConfig(rancher);
        }
        throw new ImageToolException("环境 " + env + " 未配置 k8s 或 rancher 的镜像仓库信息");
    }

    private static RegistryConfig k8sRegistryConfig(K8s k8s) {
        return registryConfig(
                required(k8s.getImageRegistryUrl(),
                        "k8s.imageRegistryUrl（CMR 控制台根地址或完整 Integration API 前缀）"),
                required(k8s.getImageRegistryNamespace(),
                        "k8s.imageRegistryNamespace（CMR Integration API 的 namespace，如 cmr）"),
                k8s.getImageRegistryIntegration(),
                required(k8s.getToken(), "k8s.token"),
                "k8s.token");
    }

    private static RegistryConfig rancherRegistryConfig(Rancher rancher) {
        return registryConfig(
                required(rancher.getImageRegistryUrl(),
                        "rancher.imageRegistryUrl（CMR 控制台根地址或完整 Integration API 前缀）"),
                required(rancher.getImageRegistryNamespace(),
                        "rancher.imageRegistryNamespace（CMR Integration API 的 namespace，如 cmr）"),
                rancher.getImageRegistryIntegration(),
                required(rancher.getImageRegistryToken(),
                        "rancher.imageRegistryToken（CMR Integration API 的独立 Bearer Token）"),
                "rancher.imageRegistryToken");
    }

    private static RegistryConfig registryConfig(String url, String namespace,
                                                 String integrationValue, String token,
                                                 String tokenKey) {
        String integration = firstNonBlank(integrationValue, "harbor");
        String apiBase = normalizeBase(url);
        return new RegistryConfig(apiBase, namespace, integration, token, tokenKey);
    }

    private static boolean hasRegistryConfig(K8s k8s) {
        return anyText(k8s.getImageRegistryUrl(), k8s.getImageRegistryNamespace(),
                k8s.getImageRegistryIntegration());
    }

    private static boolean hasRegistryConfig(Rancher rancher) {
        return anyText(rancher.getImageRegistryUrl(), rancher.getImageRegistryNamespace(),
                rancher.getImageRegistryIntegration(), rancher.getImageRegistryToken());
    }

    private static boolean anyText(String... values) {
        for (String value : values) {
            if (value != null && !value.isBlank()) {
                return true;
            }
        }
        return false;
    }

    static String normalizeBase(String raw) {
        String value = raw.trim();
        while (value.endsWith("/")) {
            value = value.substring(0, value.length() - 1);
        }
        String full = "/integrations/v1alpha1/namespaces";
        if (value.endsWith(full)) {
            return value;
        }
        if (value.endsWith("/integrations/v1alpha1")) {
            return value + "/namespaces";
        }
        return value + full;
    }

    private static ImageArtifact artifact(JsonNode item) {
        String id = text(item, "metadata", "name");
        List<String> tags = new ArrayList<>();
        JsonNode tagNodes = item.path("spec").path("properties").path("tags");
        if (tagNodes.isArray()) {
            for (JsonNode tag : tagNodes) {
                String name = tag.isTextual() ? tag.asText() : tag.path("name").asText("");
                if (!name.isBlank() && !tags.contains(name)) {
                    tags.add(name);
                }
            }
        }
        if (tags.isEmpty() && !id.isBlank() && !id.startsWith("sha256:")) {
            tags.add(id);
        }
        String digest = id.startsWith("sha256:")
                ? id : text(item, "spec", "properties", "digest");
        String pullReference = firstNonBlank(
                text(item, "spec", "address", "url"),
                text(item, "spec", "properties", "address", "url"),
                text(item, "spec", "properties", "pullCommand"));
        return new ImageArtifact(id, List.copyOf(tags), digest, pullReference,
                firstNonBlank(text(item, "metadata", "creationTimestamp"),
                        text(item, "spec", "properties", "createdAt")));
    }

    private static Map<String, String> labels(JsonNode item) {
        Map<String, String> result = new LinkedHashMap<>();
        item.path("metadata").path("labels").properties()
                .forEach(entry -> result.put(entry.getKey(), entry.getValue().asText("")));
        return Map.copyOf(result);
    }

    private <T> Page<T> page(JsonNode root, List<T> items, int page) {
        int pageSize = runtimeProperties.getTools().getImageRegistry().getPageSize();
        JsonNode totalNode = root.path("metadata").path("totalItems");
        int totalItems = totalNode.isNumber() ? totalNode.asInt() : items.size();
        boolean hasMore = totalNode.isNumber()
                ? (long) page * pageSize < totalItems
                : pageSize > 0 && items.size() >= pageSize;
        return new Page<>(List.copyOf(items), page, pageSize, totalItems, hasMore);
    }

    private static String text(JsonNode node, String... path) {
        JsonNode current = node;
        for (String part : path) {
            current = current == null ? null : current.get(part);
        }
        return current == null || current.isNull() || !current.isValueNode()
                ? "" : current.asText("");
    }

    private static String segment(String value) {
        return URLEncoder.encode(value == null ? "" : value.trim(), StandardCharsets.UTF_8)
                .replace("+", "%20");
    }

    private static String required(String value, String key) {
        if (value == null || value.isBlank()) {
            throw new ImageToolException("环境缺少必填配置：" + key);
        }
        return value.trim();
    }

    private static String firstNonBlank(String... values) {
        for (String value : values) {
            if (value != null && !value.isBlank()) {
                return value.trim();
            }
        }
        return "";
    }

    private static String safeMessage(Throwable error) {
        Throwable current = error;
        while (current.getCause() != null && current.getCause() != current) {
            current = current.getCause();
        }
        String message = current.getMessage();
        return message == null || message.isBlank()
                ? current.getClass().getSimpleName() : message;
    }

    private static RestTemplate buildRestTemplate(PlatformRuntimeProperties runtimeProperties) {
        int timeout = runtimeProperties.getTools().getImageRegistry().getTimeoutMs();
        HttpClient httpClient = HttpClient.newBuilder()
                .connectTimeout(Duration.ofMillis(timeout))
                .build();
        JdkClientHttpRequestFactory factory = new JdkClientHttpRequestFactory(httpClient);
        factory.setReadTimeout(Duration.ofMillis(timeout));
        return new RestTemplate(factory);
    }

    private record RegistryConfig(String apiBase, String namespace, String integration,
                                  String token, String tokenKey) {
    }

    public record Page<T>(List<T> items, int page, int pageSize,
                          int totalItems, boolean hasMore) {
    }

    public record ImageProject(String name, String integration, String address,
                               Map<String, String> labels) {
    }

    public record ImageRepository(String name, String project, String integration,
                                  String address) {
    }

    public record ImageArtifact(String id, List<String> tags, String digest,
                                String pullReference, String createdAt) {
    }
}

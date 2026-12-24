package com.md.agentplatform.server.tool.container.image;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.md.agentplatform.server.config.EnvironmentProperties.K8s;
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
import org.springframework.web.client.HttpStatusCodeException;
import org.springframework.web.client.ResourceAccessException;
import org.springframework.web.client.RestTemplate;

import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.regex.Pattern;

/**
 * 只修改工作负载 Pod 模板中一个命名容器的 image 字段。
 *
 * <p>读取、校验与更新均使用环境目录中的 k8s.url / namespace / token。Strategic Merge Patch
 * 以容器 name 作为列表合并键，因此不会把整段 containers 数组覆盖回旧值；patch 同时携带 GET
 * 时的 resourceVersion，其他并发修改会让本次更新返回 409，而不是静默覆盖。
 */
@Component
public class KubernetesImageClient {

    private static final ObjectMapper JSON = new ObjectMapper();
    private static final Pattern IMAGE_TAG =
            Pattern.compile("[A-Za-z0-9_][A-Za-z0-9_.-]{0,127}");
    private static final MediaType STRATEGIC_MERGE_PATCH =
            MediaType.parseMediaType("application/strategic-merge-patch+json");

    private final EnvironmentRegistry environmentRegistry;
    private final PlatformRuntimeProperties runtimeProperties;
    private final RestTemplate restTemplate;

    @Autowired
    public KubernetesImageClient(EnvironmentRegistry environmentRegistry,
                                 PlatformRuntimeProperties runtimeProperties) {
        this(environmentRegistry, runtimeProperties, buildRestTemplate(runtimeProperties));
    }

    KubernetesImageClient(EnvironmentRegistry environmentRegistry,
                          PlatformRuntimeProperties runtimeProperties,
                          RestTemplate restTemplate) {
        this.environmentRegistry = environmentRegistry;
        this.runtimeProperties = runtimeProperties;
        this.restTemplate = restTemplate;
    }

    public UpdateResult updateImageTag(String environment, ImageWorkload workload, String component,
                                       String requestedContainer, String registryRepository, String tag) {
        if (environment == null || environment.isBlank()) {
            throw new ImageToolException("environment 必填");
        }
        if (workload == null) {
            throw new ImageToolException("resource 只能是 deployment / statefulset / daemonset / cronjob");
        }
        if (component == null || component.isBlank()) {
            throw new ImageToolException("component 必填");
        }
        if (registryRepository == null || registryRepository.isBlank()) {
            throw new ImageToolException("repository 必填");
        }
        String imageTag = tag == null ? "" : tag.trim();
        if (!IMAGE_TAG.matcher(imageTag).matches()) {
            throw new ImageToolException("tag 不合法；只允许镜像 tag 本身，不能包含镜像地址、"
                    + "冒号、@ 或空白，如 135、v1.2.3");
        }

        ClusterConfig cluster = cluster(environment);
        String name = component.trim();
        JsonNode workloadNode = get(cluster, workload, name);
        String resourceVersion = workloadNode.path("metadata").path("resourceVersion").asText("");
        if (resourceVersion.isBlank()) {
            throw new ImageToolException("目标工作负载缺少 metadata.resourceVersion，无法安全更新");
        }

        List<JsonNode> containers = containers(workloadNode, workload);
        JsonNode target = selectContainer(containers, requestedContainer);
        String containerName = target.path("name").asText("");
        String previousImage = target.path("image").asText("");
        if (previousImage.isBlank()) {
            throw new ImageToolException("容器 " + containerName + " 当前没有 image 字段");
        }

        ParsedImage parsed = parseImage(previousImage);
        String repository = registryRepository.trim();
        if (!parsed.repositoryBase().equals(repository)
                && !parsed.repositoryBase().endsWith("/" + repository)) {
            throw new ImageToolException("当前容器镜像仓库 " + parsed.repositoryBase()
                    + " 与所选仓库 " + repository + " 不一致；本工具只替换当前镜像仓库的 tag");
        }

        String newImage = parsed.repositoryBase() + ":" + imageTag;
        if (newImage.equals(previousImage)) {
            return new UpdateResult(environment.trim(), workload.value, cluster.namespace(),
                    name, containerName, previousImage, newImage, false, resourceVersion);
        }

        ObjectNode patch = strategicMergePatch(workload, containerName, newImage, resourceVersion);
        HttpHeaders headers = headers(cluster.token());
        headers.setContentType(STRATEGIC_MERGE_PATCH);
        URI uri = resourceUri(cluster, workload, name);
        try {
            ResponseEntity<String> response = restTemplate.exchange(
                    uri, HttpMethod.PATCH, new HttpEntity<>(patch.toString(), headers), String.class);
            if (!response.getStatusCode().is2xxSuccessful() || response.getBody() == null
                    || response.getBody().isBlank()) {
                throw new ImageToolException("Kubernetes 镜像更新返回空响应或非 2xx 状态");
            }
            JsonNode patched = JSON.readTree(response.getBody());
            String returnedImage = imageOf(containers(patched, workload), containerName);
            if (!newImage.equals(returnedImage)) {
                throw new ImageToolException("Kubernetes 已响应，但返回的容器镜像不是预期值");
            }
        } catch (HttpStatusCodeException e) {
            throw new ImageToolException(kubeError(e, "更新镜像"), e);
        } catch (ResourceAccessException e) {
            throw new ImageToolException("无法连接 Kubernetes API：" + safeMessage(e), e);
        } catch (ImageToolException e) {
            throw e;
        } catch (Exception e) {
            throw new ImageToolException("Kubernetes 更新响应无法解析：" + safeMessage(e), e);
        }

        // 写操作后再直接 GET 一次，确认读模型已经看到目标镜像，而不只在 patch 回包里看到。
        String verifiedImage = imageOf(containers(get(cluster, workload, name), workload), containerName);
        if (!newImage.equals(verifiedImage)) {
            throw new ImageToolException("patch 已返回成功，但复查时镜像仍为 " + verifiedImage
                    + "；请立即检查工作负载与控制器是否在回写镜像");
        }
        return new UpdateResult(environment.trim(), workload.value, cluster.namespace(),
                name, containerName, previousImage, newImage, true, resourceVersion);
    }

    private JsonNode get(ClusterConfig cluster, ImageWorkload workload, String component) {
        try {
            ResponseEntity<String> response = restTemplate.exchange(
                    resourceUri(cluster, workload, component), HttpMethod.GET,
                    new HttpEntity<>(headers(cluster.token())), String.class);
            if (!response.getStatusCode().is2xxSuccessful() || response.getBody() == null
                    || response.getBody().isBlank()) {
                throw new ImageToolException("Kubernetes 返回空响应或非 2xx 状态");
            }
            JsonNode root = JSON.readTree(response.getBody());
            if ("Status".equals(root.path("kind").asText())) {
                throw new ImageToolException("Kubernetes API 错误：" + root.path("message").asText());
            }
            return root;
        } catch (HttpStatusCodeException e) {
            throw new ImageToolException(kubeError(e, "读取工作负载"), e);
        } catch (ResourceAccessException e) {
            throw new ImageToolException("无法连接 Kubernetes API：" + safeMessage(e), e);
        } catch (ImageToolException e) {
            throw e;
        } catch (Exception e) {
            throw new ImageToolException("Kubernetes 响应无法解析：" + safeMessage(e), e);
        }
    }

    private ClusterConfig cluster(String environment) {
        K8s k8s;
        try {
            k8s = environmentRegistry.k8s(environment.trim());
        } catch (RuntimeException e) {
            throw new ImageToolException(safeMessage(e), e);
        }
        String url = required(k8s.getUrl(), "k8s.url");
        String namespace = required(k8s.getNamespace(), "k8s.namespace");
        String token = required(k8s.getToken(), "k8s.token");
        while (url.endsWith("/")) {
            url = url.substring(0, url.length() - 1);
        }
        return new ClusterConfig(url, namespace, token);
    }

    private URI resourceUri(ClusterConfig cluster, ImageWorkload workload, String component) {
        return URI.create(cluster.baseUrl() + String.format(workload.pathTemplate,
                segment(cluster.namespace()), segment(component)));
    }

    private static List<JsonNode> containers(JsonNode root, ImageWorkload workload) {
        JsonNode podSpec;
        if (workload == ImageWorkload.CRONJOB) {
            podSpec = root.path("spec").path("jobTemplate").path("spec")
                    .path("template").path("spec");
        } else {
            podSpec = root.path("spec").path("template").path("spec");
        }
        JsonNode nodes = podSpec.path("containers");
        List<JsonNode> result = new ArrayList<>();
        if (nodes.isArray()) {
            nodes.forEach(result::add);
        }
        return result;
    }

    private static JsonNode selectContainer(List<JsonNode> containers, String requested) {
        if (containers.isEmpty()) {
            throw new ImageToolException("目标工作负载没有普通容器，不能修改 initContainer 的镜像");
        }
        if (requested != null && !requested.isBlank()) {
            String name = requested.trim();
            for (JsonNode container : containers) {
                if (name.equals(container.path("name").asText())) {
                    return container;
                }
            }
            throw new ImageToolException("未找到容器 " + name + "，可选容器: " + names(containers));
        }
        if (containers.size() > 1) {
            throw new ImageToolException("工作负载包含多个容器，必须指定 container；可选容器: "
                    + names(containers));
        }
        return containers.get(0);
    }

    private static String imageOf(List<JsonNode> containers, String name) {
        for (JsonNode container : containers) {
            if (name.equals(container.path("name").asText())) {
                return container.path("image").asText("");
            }
        }
        return "";
    }

    private static ObjectNode strategicMergePatch(ImageWorkload workload, String container,
                                                   String image, String resourceVersion) {
        ObjectNode patch = JSON.createObjectNode();
        patch.putObject("metadata").put("resourceVersion", resourceVersion);
        ObjectNode templateSpec;
        if (workload == ImageWorkload.CRONJOB) {
            templateSpec = patch.putObject("spec").putObject("jobTemplate")
                    .putObject("spec").putObject("template").putObject("spec");
        } else {
            templateSpec = patch.putObject("spec").putObject("template").putObject("spec");
        }
        ArrayNode containers = templateSpec.putArray("containers");
        containers.addObject().put("name", container).put("image", image);
        return patch;
    }

    public static ParsedImage parseImage(String image) {
        String withoutDigest = image;
        int at = withoutDigest.indexOf('@');
        if (at >= 0) {
            withoutDigest = withoutDigest.substring(0, at);
        }
        int slash = withoutDigest.lastIndexOf('/');
        int colon = withoutDigest.lastIndexOf(':');
        if (colon > slash) {
            return new ParsedImage(withoutDigest.substring(0, colon),
                    withoutDigest.substring(colon + 1));
        }
        return new ParsedImage(withoutDigest, "");
    }

    private String kubeError(HttpStatusCodeException error, String action) {
        int status = error.getStatusCode().value();
        String reason;
        if (status == 401) {
            reason = "鉴权失败（HTTP 401），请检查环境 k8s.token";
        } else if (status == 403) {
            reason = "无权" + action + "（HTTP 403），请检查环境 token 的 Kubernetes RBAC";
        } else if (status == 404) {
            reason = "目标工作负载不存在或 namespace 不匹配（HTTP 404）";
        } else if (status == 409) {
            reason = "工作负载在读取后已被其他操作修改（HTTP 409），本次未覆盖，请重新读取后再更新";
        } else {
            reason = action + "失败（HTTP " + status + "）";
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

    private static HttpHeaders headers(String token) {
        HttpHeaders headers = new HttpHeaders();
        headers.setBearerAuth(token);
        headers.setAccept(List.of(MediaType.APPLICATION_JSON));
        return headers;
    }

    private static String names(List<JsonNode> containers) {
        return containers.stream().map(node -> node.path("name").asText("")).toList().toString();
    }

    private static String segment(String value) {
        return URLEncoder.encode(value.trim(), StandardCharsets.UTF_8).replace("+", "%20");
    }

    private static String required(String value, String key) {
        if (value == null || value.isBlank()) {
            throw new ImageToolException("环境缺少必填配置：" + key);
        }
        return value.trim();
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

    public record ParsedImage(String repositoryBase, String tag) {
    }

    public record UpdateResult(String environment, String resource, String namespace,
                               String component, String container, String previousImage,
                               String image, boolean changed, String resourceVersion) {
    }

    private record ClusterConfig(String baseUrl, String namespace, String token) {
    }
}

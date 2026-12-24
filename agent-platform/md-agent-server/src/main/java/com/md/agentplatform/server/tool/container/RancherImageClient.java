package com.md.agentplatform.server.tool.container;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.md.agentplatform.server.tool.container.image.ImageToolException;
import com.md.agentplatform.server.tool.container.image.ImageWorkload;
import com.md.agentplatform.server.tool.container.image.KubernetesImageClient;
import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.List;

/**
 * 通过 Rancher 集群代理修改工作负载 Pod 模板中的一个普通容器镜像。
 *
 * <p>Kubernetes 对象仍使用 Strategic Merge Patch，并携带读取时的 resourceVersion；PATCH 后重新
 * GET 核对目标镜像。此客户端只读取环境目录 rancher 分组，与 Portal 的 KubernetesImageClient 分离。
 */
@Component
class RancherImageClient {

    private static final ObjectMapper JSON = new ObjectMapper();

    private final RancherClient client;

    RancherImageClient(RancherClient client) {
        this.client = client;
    }

    UpdateResult updateImageTag(String environment, ImageWorkload workload, String component,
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
        if (!imageTag.matches("[A-Za-z0-9_][A-Za-z0-9_.-]{0,127}")) {
            throw new ImageToolException("tag 不合法；只允许镜像 tag 本身，不能包含镜像地址、"
                    + "冒号、@ 或空白，如 135、v1.2.3");
        }

        String env = environment.trim();
        String clusterId = client.clusterId(env);
        String namespace = client.namespace(env);
        String name = component.trim();
        String path = resourcePath(namespace, workload, name);
        JsonNode workloadNode = client.getJson(env, path, java.util.Map.of());
        String resourceVersion = workloadNode.path("metadata").path("resourceVersion").asText("");
        if (resourceVersion.isBlank()) {
            throw new ImageToolException("目标工作负载缺少 metadata.resourceVersion，无法安全更新");
        }

        JsonNode target = selectContainer(containers(workloadNode, workload), requestedContainer);
        String containerName = target.path("name").asText("");
        String previousImage = target.path("image").asText("");
        if (previousImage.isBlank()) {
            throw new ImageToolException("容器 " + containerName + " 当前没有 image 字段");
        }

        KubernetesImageClient.ParsedImage parsed = KubernetesImageClient.parseImage(previousImage);
        String repository = registryRepository.trim();
        if (!parsed.repositoryBase().equals(repository)
                && !parsed.repositoryBase().endsWith("/" + repository)) {
            throw new ImageToolException("当前容器镜像仓库 " + parsed.repositoryBase()
                    + " 与所选仓库 " + repository + " 不一致；本工具只替换当前镜像仓库的 tag");
        }

        String newImage = parsed.repositoryBase() + ":" + imageTag;
        if (newImage.equals(previousImage)) {
            return new UpdateResult(env, clusterId, workload.value(), namespace, name, containerName,
                    previousImage, newImage, false, resourceVersion);
        }

        ObjectNode patch = strategicMergePatch(workload, containerName, newImage, resourceVersion);
        JsonNode patched = client.patchJson(env, path, patch);
        String returnedImage = imageOf(containers(patched, workload), containerName);
        if (!newImage.equals(returnedImage)) {
            throw new ImageToolException("Rancher 已响应，但返回的容器镜像不是预期值");
        }

        String verifiedImage = imageOf(containers(client.getJson(env, path, java.util.Map.of()), workload),
                containerName);
        if (!newImage.equals(verifiedImage)) {
            throw new ImageToolException("PATCH 已返回成功，但复查时镜像仍为 " + verifiedImage
                    + "；请立即检查工作负载与控制器是否在回写镜像");
        }
        return new UpdateResult(env, clusterId, workload.value(), namespace, name, containerName,
                previousImage, newImage, true, resourceVersion);
    }

    private static String resourcePath(String namespace, ImageWorkload workload, String component) {
        return String.format(workload.pathTemplate(), RancherClient.segment(namespace),
                RancherClient.segment(component));
    }

    private static List<JsonNode> containers(JsonNode root, ImageWorkload workload) {
        JsonNode podSpec;
        if (workload == ImageWorkload.CRONJOB) {
            podSpec = root.path("spec").path("jobTemplate").path("spec")
                    .path("template").path("spec");
        } else {
            podSpec = root.path("spec").path("template").path("spec");
        }
        List<JsonNode> result = new ArrayList<>();
        JsonNode nodes = podSpec.path("containers");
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

    private static String names(List<JsonNode> containers) {
        return containers.stream().map(node -> node.path("name").asText("")).toList().toString();
    }

    record UpdateResult(String environment, String clusterId, String resource, String namespace,
                        String component, String container, String previousImage, String image,
                        boolean changed, String resourceVersion) {
    }
}

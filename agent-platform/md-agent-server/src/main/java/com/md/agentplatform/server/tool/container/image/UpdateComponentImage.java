package com.md.agentplatform.server.tool.container.image;

import com.fasterxml.jackson.databind.node.ObjectNode;
import com.md.agentplatform.server.agent.PlatformTool;
import io.agentscope.core.tool.Tool;
import io.agentscope.core.tool.ToolParam;
import org.springframework.stereotype.Component;

/**
 * 更新工作负载容器镜像 tag。该工具是写操作：先查 CMR 制品确认 tag 存在，再读取 K8s 当前镜像、
 * 校验仓库与容器，最后用带 resourceVersion 的 Strategic Merge Patch 更新并复查。
 */
@Component
@PlatformTool
public class UpdateComponentImage {

    private final ImageRegistryClient registryClient;
    private final KubernetesImageClient kubernetesClient;

    public UpdateComponentImage(ImageRegistryClient registryClient,
                                KubernetesImageClient kubernetesClient) {
        this.registryClient = registryClient;
        this.kubernetesClient = kubernetesClient;
    }

    @Tool(
            name = "update-component-image",
            description = """
                    修改 Portal Kubernetes（UAT/生产环境）工作负载中指定容器使用的镜像 tag，是写操作
                    并触发工作负载滚动更新。Rancher 测试环境不要调用本工具，应使用
                    rancher-update-component-image。
                    必须已经沿 get-image-projects → get-image-repositories → get-image-artifacts
                    查询过目标环境，并向用户确认环境、工作负载、容器、旧镜像和新 tag。
                    本工具保留容器当前镜像地址，只替换 tag；registryProject/repository/tag 用于向 CMR
                    独立校验制品存在且属于该仓库，不能用来跨仓库替换镜像地址。
                    支持 deployment（默认）、statefulset、daemonset、cronjob；terminal Pod、Job、
                    ReplicaSet 不应直接改。多容器工作负载必须传 container；单容器可省略。
                    token 和环境连接信息只从环境目录读取。成功后返回 previousImage、image、changed；
                    changed=false 表示目标镜像已经是该 tag，没有发出写请求。
                    """,
            readOnly = false)
    public String update(
            @ToolParam(name = "environment", description = "环境名（必填），如 cameroon-uat", required = true)
            String environment,
            @ToolParam(name = "instance", required = false, description = "环境分组实例编码（选填；该环境的分组绑定多个实例时必填，可先调用 list-environment-instances 查询）") String instance,
            @ToolParam(name = "component", description = "工作负载名（必填），如 risk-web", required = true)
            String component,
            @ToolParam(name = "registryProject", description = "CMR 项目名（必填），如 mtn", required = true)
            String registryProject,
            @ToolParam(name = "repository", description = "CMR 镜像仓库名（必填），如 mindigital-risk-web", required = true)
            String repository,
            @ToolParam(name = "tag", description = "新镜像 tag（必填），必须来自 get-image-artifacts 的 tags", required = true)
            String tag,
            @ToolParam(name = "container", description = "容器名；多容器工作负载必填", required = false) String container,
            @ToolParam(name = "resource", description = "工作负载类型，默认 deployment；可选 deployment / statefulset / daemonset / cronjob", required = false)
            String resource) {
        String tool = "update-component-image";
        try {
            String env = ImageToolJson.required(environment, "environment");
            String componentName = ImageToolJson.required(component, "component");
            String project = ImageToolJson.required(registryProject, "registryProject");
            String repositoryName = ImageToolJson.required(repository, "repository");
            String imageTag = ImageToolJson.required(tag, "tag");
            ImageWorkload workload = ImageWorkload.from(resource);
            if (workload == null) {
                throw new ImageToolException("不支持的工作负载类型: " + resource
                        + "；可选 deployment / statefulset / daemonset / cronjob");
            }

            ImageRegistryClient.ImageArtifact artifact =
                    registryClient.requireArtifact(env, project, repositoryName, imageTag);
            KubernetesImageClient.UpdateResult result = kubernetesClient.updateImageTag(
                    env, workload, componentName, container, repositoryName, imageTag);

            ObjectNode out = ImageToolJson.success(tool, env);
            out.put("resource", result.resource());
            out.put("namespace", result.namespace());
            out.put("component", result.component());
            out.put("container", result.container());
            out.put("registryProject", project);
            out.put("repository", repositoryName);
            out.put("tag", imageTag);
            out.put("artifactValidated", true);
            out.put("artifact", artifact.id());
            out.put("previousImage", result.previousImage());
            out.put("image", result.image());
            out.put("changed", result.changed());
            out.put("message", result.changed()
                    ? "镜像 tag 已更新并复查成功，工作负载将由 Kubernetes 控制器滚动更新"
                    : "目标容器已经使用该镜像，无需更新");
            return out.toString();
        } catch (RuntimeException e) {
            return ImageToolJson.failure(tool, e);
        }
    }
}

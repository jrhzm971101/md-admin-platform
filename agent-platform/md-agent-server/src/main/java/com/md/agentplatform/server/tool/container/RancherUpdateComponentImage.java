package com.md.agentplatform.server.tool.container;

import com.fasterxml.jackson.databind.node.ObjectNode;
import com.md.agentplatform.server.agent.PlatformTool;
import com.md.agentplatform.server.tool.container.image.ImageRegistryClient;
import com.md.agentplatform.server.tool.container.image.ImageToolException;
import com.md.agentplatform.server.tool.container.image.ImageToolJson;
import com.md.agentplatform.server.tool.container.image.ImageWorkload;
import io.agentscope.core.tool.Tool;
import io.agentscope.core.tool.ToolParam;
import org.springframework.stereotype.Component;

/**
 * Rancher 测试环境的镜像更新写工具。先校验 CMR 制品，再用 Rancher 集群代理做带版本 PATCH 并复查。
 * UAT/生产的 Portal 更新仍由 update-component-image 负责。
 */
@Component
@PlatformTool
public class RancherUpdateComponentImage {

    private static final String TOOL = "rancher-update-component-image";

    private final ImageRegistryClient registryClient;
    private final RancherImageClient rancherClient;

    public RancherUpdateComponentImage(ImageRegistryClient registryClient,
                                       RancherImageClient rancherClient) {
        this.registryClient = registryClient;
        this.rancherClient = rancherClient;
    }

    @Tool(
            name = TOOL,
            description = """
                    修改 Rancher 测试环境工作负载中指定容器的镜像 tag，是写操作并触发滚动更新。

                    仅用于配置了环境目录 rancher 分组的 Rancher 环境；UAT/生产的 Portal 环境继续使用
                    update-component-image。必须先沿 get-image-projects → get-image-repositories →
                    get-image-artifacts 查询并确认环境、工作负载、容器、旧镜像和新 tag。registryProject /
                    repository / tag 用于向 CMR 独立校验制品；本工具只替换当前镜像地址的 tag，不能跨仓库迁移。
                    支持 deployment（默认）/ statefulset / daemonset / cronjob；多容器必须传 container。
                    """,
            readOnly = false)
    public String update(
            @ToolParam(name = "environment", description = "Rancher 环境名（必填），如 cameroon-test", required = true)
            String environment,
            @ToolParam(name = "component", description = "工作负载名（必填）", required = true)
            String component,
            @ToolParam(name = "registryProject", description = "CMR 项目名（必填）", required = true)
            String registryProject,
            @ToolParam(name = "repository", description = "CMR 镜像仓库名（必填）", required = true)
            String repository,
            @ToolParam(name = "tag", description = "新镜像 tag（必填），必须来自 get-image-artifacts 的 tags", required = true)
            String tag,
            @ToolParam(name = "container", description = "容器名；多容器工作负载必填", required = false)
            String container,
            @ToolParam(name = "resource", description = "默认 deployment；可选 deployment / statefulset / daemonset / cronjob", required = false)
            String resource) {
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
            RancherImageClient.UpdateResult result = rancherClient.updateImageTag(
                    env, workload, componentName, container, repositoryName, imageTag);

            ObjectNode out = ImageToolJson.success(TOOL, env);
            out.put("provider", "rancher");
            out.put("clusterId", result.clusterId());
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
                    ? "Rancher 目标工作负载的镜像 tag 已更新并复查成功，控制器将异步滚动更新"
                    : "目标容器已经使用该镜像，无需更新");
            return out.toString();
        } catch (RuntimeException e) {
            return ImageToolJson.failure(TOOL, e);
        }
    }
}

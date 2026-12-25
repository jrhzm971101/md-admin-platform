package com.md.agentplatform.server.tool.container;

import com.fasterxml.jackson.databind.node.ObjectNode;
import com.md.agentplatform.server.agent.PlatformTool;
import com.md.agentplatform.server.tool.container.image.ImageToolException;
import com.md.agentplatform.server.tool.container.image.ImageToolJson;
import com.md.agentplatform.server.tool.container.image.ImageWorkload;
import io.agentscope.core.tool.Tool;
import io.agentscope.core.tool.ToolParam;
import org.springframework.stereotype.Component;

/**
 * Rancher 测试环境的镜像更新写工具。镜像直接取自 CICD 流水线 docker build 产物，与 CMR 镜像仓库
 * 无关；通过 Rancher 集群代理做带 resourceVersion 的 PATCH 并复查。UAT/生产的 Portal 更新仍由
 * update-component-image 负责。
 */
@Component
@PlatformTool
public class RancherUpdateComponentImage {

    private static final String TOOL = "rancher-update-component-image";

    private final RancherImageClient rancherClient;

    public RancherUpdateComponentImage(RancherImageClient rancherClient) {
        this.rancherClient = rancherClient;
    }

    @Tool(
            name = TOOL,
            description = """
                    修改 Rancher 测试环境工作负载中指定容器的镜像，是写操作并触发滚动更新。

                    仅用于配置了环境目录 rancher 分组的 Rancher 环境；UAT/生产的 Portal 环境继续使用
                    update-component-image。测试 Rancher 与 CMR 仓库隔离，不要调用 get-image-* 查询 CMR；
                    目标镜像直接使用 CICD 流水线 docker build 输出的完整镜像引用（含仓库地址与 tag 或 digest）。
                    写前必须向用户确认环境、工作负载、容器、当前镜像和目标镜像。本工具不做 CMR 制品校验，
                    直接把容器镜像替换为传入的完整引用并回读验证。
                    支持 deployment（默认）/ statefulset / daemonset / cronjob；多容器必须传 container。
                    """,
            readOnly = false)
    public String update(
            @ToolParam(name = "environment", description = "Rancher 环境名（必填），如 cameroon-test", required = true)
            String environment,
            @ToolParam(name = "instance", required = false, description = "环境分组实例编码（选填；该环境的分组绑定多个实例时必填，可先调用 list-environment-instances 查询）") String instance,
            @ToolParam(name = "component", description = "工作负载名（必填）", required = true)
            String component,
            @ToolParam(name = "image", description = "完整目标镜像引用（必填），来自 CICD 流水线 docker build 产物，如 registry.example.com/team/app:135", required = true)
            String image,
            @ToolParam(name = "container", description = "容器名；多容器工作负载必填", required = false)
            String container,
            @ToolParam(name = "resource", description = "默认 deployment；可选 deployment / statefulset / daemonset / cronjob", required = false)
            String resource) {
        try {
            String env = ImageToolJson.required(environment, "environment");
            String componentName = ImageToolJson.required(component, "component");
            String targetImage = ImageToolJson.required(image, "image");
            ImageWorkload workload = ImageWorkload.from(resource);
            if (workload == null) {
                throw new ImageToolException("不支持的工作负载类型: " + resource
                        + "；可选 deployment / statefulset / daemonset / cronjob");
            }

            RancherImageClient.UpdateResult result = rancherClient.updateComponentImage(
                    env, workload, componentName, container, targetImage);

            ObjectNode out = ImageToolJson.success(TOOL, env);
            out.put("provider", "rancher");
            out.put("clusterId", result.clusterId());
            out.put("resource", result.resource());
            out.put("namespace", result.namespace());
            out.put("component", result.component());
            out.put("container", result.container());
            out.put("imageSource", "cicd");
            out.put("previousImage", result.previousImage());
            out.put("image", result.image());
            out.put("changed", result.changed());
            out.put("message", result.changed()
                    ? "Rancher 目标工作负载的镜像已更新并复查成功，控制器将异步滚动更新"
                    : "目标容器已经使用该镜像，无需更新");
            return out.toString();
        } catch (RuntimeException e) {
            return ImageToolJson.failure(TOOL, e);
        }
    }
}

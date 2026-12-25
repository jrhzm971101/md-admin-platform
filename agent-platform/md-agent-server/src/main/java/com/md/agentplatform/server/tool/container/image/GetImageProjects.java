package com.md.agentplatform.server.tool.container.image;

import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.md.agentplatform.server.agent.PlatformTool;
import io.agentscope.core.tool.Tool;
import io.agentscope.core.tool.ToolParam;
import org.springframework.stereotype.Component;

/** 查询 CMR 中已接入 ImageRegistry 的项目。 */
@Component
@PlatformTool
public class GetImageProjects {

    private final ImageRegistryClient client;

    public GetImageProjects(ImageRegistryClient client) {
        this.client = client;
    }

    @Tool(
            name = "get-image-projects",
            description = """
                    查询指定环境的 CMR 镜像仓库项目，仅适用于 UAT/生产的 Portal 环境（k8s 分组）。
                    测试 Rancher 与 CMR 仓库隔离，Rancher 环境调用会被拒绝且镜像来自 CICD。
                    CMR 地址、namespace、integration 和 Bearer token 由环境目录的 k8s 配置提供，
                    不接受模型传入凭据。本工具只访问 CMR Integration API，不访问集群。
                    返回每个项目的 name、integration、address 与 labels；更新镜像时把项目 name
                    传给 get-image-repositories。结果分页，hasMore=true 时用 page+1 继续查询。
                    """,
            readOnly = true)
    public String list(
            @ToolParam(name = "environment", description = "环境名（必填），如 cameroon-uat", required = true)
            String environment,
            @ToolParam(name = "instance", required = false, description = "环境分组实例编码（选填；该环境的分组绑定多个实例时必填，可先调用 list-environment-instances 查询）") String instance,
            @ToolParam(name = "page", description = "页码，从 1 开始，默认 1", required = false) String page) {
        String tool = "get-image-projects";
        try {
            String env = ImageToolJson.required(environment, "environment");
            ImageRegistryClient.Page<ImageRegistryClient.ImageProject> result =
                    client.listProjects(env, ImageToolJson.page(page));
            ObjectNode out = ImageToolJson.success(tool, env);
            out.set("pagination", ImageToolJson.pagination(
                    result.page(), result.pageSize(), result.totalItems(), result.hasMore()));
            ArrayNode projects = out.putArray("projects");
            for (ImageRegistryClient.ImageProject project : result.items()) {
                ObjectNode node = projects.addObject();
                node.put("name", project.name());
                node.put("integration", project.integration());
                node.put("address", project.address());
                ObjectNode labels = node.putObject("labels");
                project.labels().forEach(labels::put);
            }
            return out.toString();
        } catch (RuntimeException e) {
            return ImageToolJson.failure(tool, e);
        }
    }
}

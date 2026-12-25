package com.md.agentplatform.server.tool.container.image;

import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.md.agentplatform.server.agent.PlatformTool;
import io.agentscope.core.tool.Tool;
import io.agentscope.core.tool.ToolParam;
import org.springframework.stereotype.Component;

/** 按 CMR 项目查询镜像仓库。 */
@Component
@PlatformTool
public class GetImageRepositories {

    private final ImageRegistryClient client;

    public GetImageRepositories(ImageRegistryClient client) {
        this.client = client;
    }

    @Tool(
            name = "get-image-repositories",
            description = """
                    查询指定环境的 CMR 项目下有哪些镜像仓库。project 必须来自
                    get-image-projects 返回的 name。返回仓库 name、project、integration、address；
                    更新镜像时把所选仓库 name 作为 repository，继续调用 get-image-artifacts。
                    结果分页，hasMore=true 时用 page+1 继续查询。
                    """,
            readOnly = true)
    public String list(
            @ToolParam(name = "environment", description = "环境名（必填），如 cameroon-uat", required = true)
            String environment,
            @ToolParam(name = "instance", required = false, description = "环境分组实例编码（选填；该环境的分组绑定多个实例时必填，可先调用 list-environment-instances 查询）") String instance,
            @ToolParam(name = "project", description = "CMR 项目名（必填），如 mtn", required = true)
            String project,
            @ToolParam(name = "page", description = "页码，从 1 开始，默认 1", required = false) String page) {
        String tool = "get-image-repositories";
        try {
            String env = ImageToolJson.required(environment, "environment");
            String projectName = ImageToolJson.required(project, "project");
            ImageRegistryClient.Page<ImageRegistryClient.ImageRepository> result =
                    client.listRepositories(env, projectName, ImageToolJson.page(page));
            ObjectNode out = ImageToolJson.success(tool, env);
            out.put("project", projectName);
            out.set("pagination", ImageToolJson.pagination(
                    result.page(), result.pageSize(), result.totalItems(), result.hasMore()));
            ArrayNode repositories = out.putArray("repositories");
            for (ImageRegistryClient.ImageRepository repository : result.items()) {
                ObjectNode node = repositories.addObject();
                node.put("name", repository.name());
                node.put("project", repository.project());
                node.put("integration", repository.integration());
                node.put("address", repository.address());
            }
            return out.toString();
        } catch (RuntimeException e) {
            return ImageToolJson.failure(tool, e);
        }
    }
}

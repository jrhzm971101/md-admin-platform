package com.md.agentplatform.server.tool.container.image;

import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.md.agentplatform.server.agent.PlatformTool;
import io.agentscope.core.tool.Tool;
import io.agentscope.core.tool.ToolParam;
import org.springframework.stereotype.Component;

/** 按项目和镜像仓库查询制品及其 tag。 */
@Component
@PlatformTool
public class GetImageArtifacts {

    private final ImageRegistryClient client;

    public GetImageArtifacts(ImageRegistryClient client) {
        this.client = client;
    }

    @Tool(
            name = "get-image-artifacts",
            description = """
                    查询指定环境的 CMR 项目和镜像仓库下的制品。project 和 repository 必须逐级来自
                    get-image-projects、get-image-repositories。只适用于 UAT/生产的 Portal 环境；
                    测试 Rancher 与 CMR 隔离，镜像来自 CICD 流水线，不要用本工具查询。
                    每个制品返回 id、tags、digest、pullReference、createdAt；Portal 环境部署新版本时
                    从 tags 中明确选定一个 tag 传给 update-component-image，不能凭印象构造 tag。
                    hasMore=true 时用 page+1 继续查询。
                    """,
            readOnly = true)
    public String list(
            @ToolParam(name = "environment", description = "环境名（必填），如 cameroon-uat", required = true)
            String environment,
            @ToolParam(name = "instance", required = false, description = "环境分组实例编码（选填；该环境的分组绑定多个实例时必填，可先调用 list-environment-instances 查询）") String instance,
            @ToolParam(name = "project", description = "CMR 项目名（必填），如 mtn", required = true)
            String project,
            @ToolParam(name = "repository", description = "镜像仓库名（必填），如 mindigital-risk-web", required = true)
            String repository,
            @ToolParam(name = "page", description = "页码，从 1 开始，默认 1", required = false) String page) {
        String tool = "get-image-artifacts";
        try {
            String env = ImageToolJson.required(environment, "environment");
            String projectName = ImageToolJson.required(project, "project");
            String repositoryName = ImageToolJson.required(repository, "repository");
            ImageRegistryClient.Page<ImageRegistryClient.ImageArtifact> result =
                    client.listArtifacts(env, projectName, repositoryName, ImageToolJson.page(page));
            ObjectNode out = ImageToolJson.success(tool, env);
            out.put("project", projectName);
            out.put("repository", repositoryName);
            out.set("pagination", ImageToolJson.pagination(
                    result.page(), result.pageSize(), result.totalItems(), result.hasMore()));
            ArrayNode artifacts = out.putArray("artifacts");
            for (ImageRegistryClient.ImageArtifact artifact : result.items()) {
                ObjectNode node = artifacts.addObject();
                node.put("id", artifact.id());
                node.set("tags", ImageToolJson.strings(artifact.tags()));
                node.put("digest", artifact.digest());
                node.put("pullReference", artifact.pullReference());
                node.put("createdAt", artifact.createdAt());
            }
            return out.toString();
        } catch (RuntimeException e) {
            return ImageToolJson.failure(tool, e);
        }
    }
}

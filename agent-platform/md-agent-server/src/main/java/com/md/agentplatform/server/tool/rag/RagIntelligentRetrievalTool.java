package com.md.agentplatform.server.tool.rag;

import com.md.agentplatform.server.agent.PlatformTool;
import com.md.agentplatform.model.rag.response.RagSearchHit;
import com.md.agentplatform.server.tools.AiTool;
import com.md.agentplatform.server.service.IntelligentRetrievalService;
import io.agentscope.core.agent.RuntimeContext;
import io.agentscope.core.tool.Tool;
import io.agentscope.core.tool.ToolParam;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;

import java.util.List;
import java.util.Objects;

@Slf4j
@Component
@PlatformTool
public class RagIntelligentRetrievalTool {

    private final IntelligentRetrievalService intelligentRetrievalService;

    public RagIntelligentRetrievalTool(
            IntelligentRetrievalService intelligentRetrievalService) {
        this.intelligentRetrievalService = intelligentRetrievalService;
    }

    @Tool(
            name = "intelligent-retrieval",
            description = "内部知识库查询工具，自动按 RuntimeContext 中的当前用户过滤文档权限",
            readOnly = true,
            concurrencySafe = true
    )
    public String search(
            @ToolParam(name = "query", description = "需要进行查询的问题") String query,
            RuntimeContext runtimeContext) {
        String userId = runtimeContext == null ? null : runtimeContext.getUserId();
        log.info("开始调用内部知识库查询, userId={}", userId);
        List<RagSearchHit> hits = intelligentRetrievalService.search(
                query, userId, 20);
        if (hits.isEmpty()) {
            return "知识库中没有找到与问题相关的文档。";
        }
        return format(hits);
    }

    private static String format(List<RagSearchHit> hits) {
        StringBuilder result = new StringBuilder();
        for (int i = 0; i < hits.size(); i++) {
            RagSearchHit hit = hits.get(i);
            String content = AiTool.cleanText(hit.content());
            if (content == null || content.isBlank()) {
                continue;
            }
            result.append('[').append(i + 1).append(']')
                    .append(" 来源:").append(channelLabel(hit.channel())).append('\n');
            if (hit.title() != null && !hit.title().isBlank()) {
                result.append("文档标题: ").append(hit.title()).append('\n');
            }
            if (hit.summary() != null && !hit.summary().isBlank()) {
                result.append("文档摘要: ").append(hit.summary()).append('\n');
            }
            result.append("文档内容:\n").append(content)
                    .append("\n文档来源: ")
                    .append(Objects.toString(hit.sourceUrl(), "未知来源"))
                    .append("\n\n");
        }
        return result.isEmpty() ? "知识库中没有找到可用的文档内容。" : result.toString();
    }

    private static String channelLabel(String channel) {
        if (channel == null) {
            return "";
        }
        return switch (channel) {
            case "wiki" -> "Wiki";
            case "upload" -> "上传文档";
            case "lark" -> "飞书";
            case "workwx" -> "企业微信";
            case "web" -> "网页";
            default -> channel;
        };
    }
}

package com.md.agentplatform.server.tool.rag;

import com.md.agentplatform.model.rag.RagIngestionResult;
import com.md.agentplatform.server.agent.PlatformTool;
import com.md.agentplatform.server.service.RagIngestionService;
import com.md.agentplatform.server.util.JsonUtil;
import io.agentscope.core.agent.RuntimeContext;
import io.agentscope.core.tool.Tool;
import io.agentscope.core.tool.ToolParam;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Component;

/**
 * 将公网 URL 或 Agent 工作区文件写入 RAG 索引。
 * 文档默认归属当前 RuntimeContext 用户且仅该用户可见。
 */
@Slf4j
@Component
@PlatformTool
public class RagDocumentProcessingTool {

    private final RagIngestionService ingestionService;

    public RagDocumentProcessingTool(RagIngestionService ingestionService) {
        this.ingestionService = ingestionService;
    }

    @Tool(
            name = "rag-document-processing",
            description = """
                    将 PDF、Word、Markdown 或文本文件解析、切片并写入 RAG 知识库。
                    支持公网 URL 和 Agent 可访问的本地路径。新文档默认仅当前用户可见。
                    """,
            readOnly = false,
            concurrencySafe = false
    )
    public String process(
            @ToolParam(
                    name = "file_path",
                    description = "文件 URL 或本地绝对路径"
            ) String filePath,
            RuntimeContext runtimeContext) {
        String userId = runtimeContext == null ? null : runtimeContext.getUserId();
        log.info("[RAG Tool] 文档入库 user={} path={}", userId, filePath);
        RagIngestionResult result = ingestionService.ingestLocation(filePath, userId);
        return JsonUtil.stringify(result);
    }
}

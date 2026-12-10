package com.md.agentplatform.server.tool.rag;

import com.md.agentplatform.model.rag.WikiSyncResult;
import com.md.agentplatform.server.agent.PlatformTool;
import com.md.agentplatform.server.service.WikiSyncService;
import com.md.agentplatform.server.util.JsonUtil;
import io.agentscope.core.agent.RuntimeContext;
import io.agentscope.core.tool.Tool;
import io.agentscope.core.tool.ToolParam;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

/**
 * 触发 Confluence Wiki 增量或全量同步。
 */
@Component
@PlatformTool
public class WikiSyncTool {

    private static final Logger log = LoggerFactory.getLogger(WikiSyncTool.class);

    private final WikiSyncService wikiSyncService;

    public WikiSyncTool(WikiSyncService wikiSyncService) {
        this.wikiSyncService = wikiSyncService;
    }

    @Tool(
            name = "wiki-sync",
            description = """
                    同步 Confluence Wiki 到 RAG 知识库。
                    full=false 时执行增量同步；full=true 时全量重建当前配置的空间。
                    这是耗时写操作，调用前应确认目标空间和同步模式。
                    """,
            readOnly = false,
            concurrencySafe = false
    )
    public String sync(
            @ToolParam(name = "full", description = "是否全量同步，默认 false")
            Boolean full,
            RuntimeContext runtimeContext) {
        String userId = runtimeContext == null ? null : runtimeContext.getUserId();
        if (userId == null || userId.isBlank()) {
            return "{\"success\":false,\"message\":\"缺少可信用户身份，不能触发 Wiki 同步\"}";
        }
        log.info("[RAG Tool] 触发 Wiki 同步 user={} full={}", userId, full);
        WikiSyncResult result = wikiSyncService.sync(Boolean.TRUE.equals(full));
        return JsonUtil.stringify(result);
    }
}

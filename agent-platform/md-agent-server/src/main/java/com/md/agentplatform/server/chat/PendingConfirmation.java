package com.md.agentplatform.server.chat;

import com.md.agentplatform.model.chat.model.ApprovalMode;
import io.agentscope.core.message.ToolUseBlock;

import java.util.List;

/** 服务端缓存的待确认工具调用；前端不能提交或修改这里的工具参数。 */
public record PendingConfirmation(
        String confirmationId,
        String agentId,
        String sessionId,
        String userId,
        ApprovalMode approvalMode,
        String runId,
        String replyId,
        List<ToolUseBlock> toolCalls,
        long createdAtMs,
        long expiresAtMs) {
}

package com.md.agentplatform.model.chat.response;

import com.md.agentplatform.model.chat.model.ApprovalMode;

import java.util.List;
import java.util.Map;

/**
 * 审批中心的一条待处理工具调用。
 *
 * <p>tool calls 的 input 已经是服务端缓存的原值；前端只能对已有 toolCallId
 * 提交 approved / denied，不能修改工具参数。
 */
public record ToolApprovalView(
        String confirmationId,
        String agentId,
        String sessionId,
        String userId,
        String targetAgentName,
        String targetSessionId,
        ApprovalMode approvalMode,
        String runId,
        String replyId,
        List<Map<String, Object>> tools,
        long createdAtMs,
        long expiresAtMs,
        String status,
        String decision,
        List<ToolApprovalDecisionView> decisions,
        String decisionBy,
        Long decisionAtMs,
        String decisionNote,
        String consumeMode,
        String resumeStatus,
        String resumeError,
        Long resumeStartedAtMs,
        Long resumeCompletedAtMs) {
}

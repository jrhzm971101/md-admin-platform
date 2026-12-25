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
        String turnId,
        String replyId,
        List<ToolUseBlock> toolCalls,
        long createdAtMs,
        long expiresAtMs,
        String status,
        String decision,
        List<ToolConfirmationDecision> decisions,
        Long consumedAtMs,
        String consumedBy,
        String consumeMode,
        String decisionNote,
        String resumeStatus,
        String resumeError,
        Long resumeStartedAtMs,
        Long resumeCompletedAtMs,
        String targetAgentName,
        String targetSessionId) {

    public static final String STATUS_PENDING = "PENDING";
    public static final String STATUS_CONSUMED = "CONSUMED";
    public static final String STATUS_EXPIRED = "EXPIRED";

    public static final String DECISION_APPROVED = "APPROVED";
    public static final String DECISION_REJECTED = "REJECTED";
    public static final String DECISION_PARTIAL = "PARTIAL";

    public static final String RESUME_NOT_STARTED = "NOT_STARTED";
    public static final String RESUME_SCHEDULED = "SCHEDULED";
    public static final String RESUME_RUNNING = "RUNNING";
    public static final String RESUME_COMPLETED = "COMPLETED";
    public static final String RESUME_WAITING_APPROVAL = "WAITING_APPROVAL";
    public static final String RESUME_FAILED = "FAILED";
    public static final String RESUME_CANCELLED = "CANCELLED";

    public boolean hasSubagentTarget() {
        return targetAgentName != null && !targetAgentName.isBlank()
                && targetSessionId != null && !targetSessionId.isBlank();
    }
}

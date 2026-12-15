package com.md.agentplatform.model.chat.response;

/**
 * 审批提交结果。
 *
 * <p>接口只确认“决定已落库、后台恢复任务已提交”，不会等待 Agent 执行完成。
 */
public record ToolApprovalDecisionResult(
        String confirmationId,
        String status,
        String decision,
        String resumeStatus,
        String message) {
}

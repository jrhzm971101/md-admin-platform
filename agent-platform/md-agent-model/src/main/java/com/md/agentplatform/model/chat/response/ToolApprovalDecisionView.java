package com.md.agentplatform.model.chat.response;

/** 一条已提交的工具审批决定，供历史记录展示。 */
public record ToolApprovalDecisionView(
        String toolCallId,
        String toolName,
        boolean approved,
        boolean applyToolRule) {
}

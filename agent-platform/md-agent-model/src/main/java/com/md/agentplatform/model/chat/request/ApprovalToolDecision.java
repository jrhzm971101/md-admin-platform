package com.md.agentplatform.model.chat.request;

/** 审批中心的单条工具决定。 */
public record ApprovalToolDecision(String toolCallId, boolean approved, Boolean applyToolRule) {

    public ApprovalToolDecision(String toolCallId, boolean approved) {
        this(toolCallId, approved, false);
    }
}

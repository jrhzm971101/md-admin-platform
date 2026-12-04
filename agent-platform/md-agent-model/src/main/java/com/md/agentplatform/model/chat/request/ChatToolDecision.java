package com.md.agentplatform.model.chat.request;

/** 对话确认中的单条工具决定。 */
public record ChatToolDecision(String toolCallId, boolean approved, Boolean applyToolRule) {
}

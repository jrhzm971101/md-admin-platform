package com.md.agentplatform.model.chat.request;

import java.util.List;

/** 对话内工具确认请求。 */
public record ConfirmRequest(
        String confirmationId,
        String sessionId,
        String userId,
        List<ChatToolDecision> decisions) {
}

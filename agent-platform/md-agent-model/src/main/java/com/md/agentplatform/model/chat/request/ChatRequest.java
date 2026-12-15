package com.md.agentplatform.model.chat.request;

import java.util.List;

/** Agent 对话请求。 */
public record ChatRequest(
        String message,
        List<ChatContentPart> parts,
        String sessionId,
        String userId) {
}

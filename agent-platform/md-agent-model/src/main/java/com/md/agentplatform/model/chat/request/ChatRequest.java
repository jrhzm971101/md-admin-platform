package com.md.agentplatform.model.chat.request;

/** Agent 对话请求。 */
public record ChatRequest(String message, String sessionId, String userId) {
}

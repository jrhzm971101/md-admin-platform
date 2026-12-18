package com.md.agentplatform.model.session.request;

/** 会话重命名；sessionId 走 body 以支持斜杠、冒号等原始字符。 */
public record SessionTitleUpdateRequest(
        String userId,
        String sessionId,
        String title) {
}

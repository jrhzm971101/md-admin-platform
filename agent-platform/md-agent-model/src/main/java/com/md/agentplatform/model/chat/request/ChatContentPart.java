package com.md.agentplatform.model.chat.request;

/**
 * 一条多模态消息片段。
 *
 * <p>{@code TEXT} 使用 text；{@code IMAGE} / {@code DOCUMENT} 使用 data（Base64）。
 */
public record ChatContentPart(
        String id,
        String type,
        String text,
        String name,
        String mimeType,
        String data,
        Long sizeBytes) {
}

package com.md.agentplatform.model.rag.response;

/**
 * 问答响应里的多模态证据资源。URL 是短期签名地址，只用于当前页面展示。
 */
public record RagResourceView(
        String resourceId,
        String modality,
        String mimeType,
        String fileName,
        String previewUrl,
        String thumbnailUrl,
        Integer pageNumber,
        Long timeStartMs,
        Long timeEndMs,
        String caption,
        String ocrText,
        String status,
        Long expiresAtMs) {
}

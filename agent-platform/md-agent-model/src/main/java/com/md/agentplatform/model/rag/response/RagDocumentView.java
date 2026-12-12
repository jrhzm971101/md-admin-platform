package com.md.agentplatform.model.rag.response;

/**
 * RAG 文档管理列表行。展示粒度是父文档，不是 chunk。
 */
public record RagDocumentView(
        String documentId,
        String title,
        String summary,
        String sourceFileName,
        String sourceUrl,
        String channel,
        String docType,
        String ownerUserId,
        String ownerName,
        String visibility,
        String spaceKey,
        String spaceName,
        String lastModified,
        Long ingestedAt) {
}

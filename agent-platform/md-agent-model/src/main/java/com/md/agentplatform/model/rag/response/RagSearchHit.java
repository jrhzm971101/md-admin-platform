package com.md.agentplatform.model.rag.response;

import java.util.List;

/**
 * 页面和 Agent 共用的单条 RAG 命中。
 */
public record RagSearchHit(
        String chunkId,
        String documentId,
        String title,
        String content,
        String summary,
        String sourceUrl,
        String channel,
        String docType,
        String spaceKey,
        double score,
        List<RagResourceView> resources) {
}

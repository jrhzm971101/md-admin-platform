package com.md.agentplatform.model.rag.response;

import java.util.Map;

/**
 * RAG 模块首页概览。
 */
public record RagModuleStatsView(
        String indexName,
        long documentCount,
        long chunkCount,
        Map<String, Long> documentsByType,
        boolean syncRunning,
        String lastSyncAt,
        String lastSyncStatus,
        String lastSyncMessage) {
}

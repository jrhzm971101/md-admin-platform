package com.md.agentplatform.model.rag;

/**
 * 文档入库结果。仅返回可审计的摘要信息，不回传向量或全文。
 */
public record RagIngestionResult(
        boolean success,
        String documentId,
        String sourceName,
        int chunksIndexed,
        String message) {
}

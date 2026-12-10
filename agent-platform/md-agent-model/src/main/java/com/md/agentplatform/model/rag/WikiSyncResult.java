package com.md.agentplatform.model.rag;

/**
 * Wiki 同步结果。
 */
public record WikiSyncResult(
        boolean success,
        String syncType,
        int spacesProcessed,
        int pagesProcessed,
        int chunksIndexed,
        int pagesSkipped,
        int pagesFailed,
        long elapsedMs,
        String message) {
}

package com.md.agentplatform.model.rag.response;

/**
 * Wiki 同步运行状态。
 */
public record WikiSyncStatusView(
        boolean running,
        String lastSyncAt,
        String lastSyncStatus,
        String lastSyncMessage) {
}

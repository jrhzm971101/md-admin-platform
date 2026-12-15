package com.md.agentplatform.server.artifact;

/** Artifact 的内部持久化快照；对象定位字段不得直接返回给客户端。 */
record ArtifactRecord(
        String artifactId,
        String turnId,
        String runId,
        String rootAgentName,
        String producerAgentName,
        String ownerId,
        String sessionId,
        String fileName,
        String mimeType,
        long sizeBytes,
        String sha256,
        String storageBucket,
        String storageKey,
        String objectVersionId,
        String status,
        String operationKey,
        long createdAtMs,
        Long readyAtMs,
        Long expiresAtMs,
        Long deletedAtMs) {

    boolean ready() {
        return ArtifactService.STATUS_READY.equals(status);
    }
}

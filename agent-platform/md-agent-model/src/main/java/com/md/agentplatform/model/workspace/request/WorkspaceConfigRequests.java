package com.md.agentplatform.model.workspace.request;

/** 工作区配置写接口的请求体。 */
public final class WorkspaceConfigRequests {

    private WorkspaceConfigRequests() {
    }

    public record SaveRequest(
            String agentName,
            String scopeType,
            String scopeId,
            String path,
            String content,
            Long expectedVersion,
            String changeNote) {
    }

    public record RollbackRequest(
            String agentName,
            String scopeType,
            String scopeId,
            String path,
            String versionId,
            Long expectedVersion,
            String changeNote) {
    }

    public record MigrateRequest(
            String agentName,
            String source,
            boolean dryRun) {
    }
}

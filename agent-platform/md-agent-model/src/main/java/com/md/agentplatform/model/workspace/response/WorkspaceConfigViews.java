package com.md.agentplatform.model.workspace.response;

import java.util.List;

/** TOS 工作区配置仓库的对外视图。 */
public final class WorkspaceConfigViews {

    private WorkspaceConfigViews() {
    }

    public record AgentRow(
            String agentName,
            long revision,
            long files,
            long deleted,
            Long updatedAtMs,
            String storageMode) {
    }

    public record EntryRow(
            String name,
            String path,
            boolean directory,
            long sizeBytes,
            long version,
            String sha256,
            Long updatedAtMs) {
    }

    public record DirectoryView(
            String agentName,
            String scopeType,
            String scopeId,
            String path,
            long revision,
            List<EntryRow> entries) {
    }

    public record FileView(
            String agentName,
            String scopeType,
            String scopeId,
            String path,
            String content,
            long sizeBytes,
            long version,
            String revision,
            String etag,
            String sha256,
            String updatedBy,
            long updatedAtMs,
            boolean truncated) {
    }

    public record SaveResult(
            String path,
            long version,
            long revision,
            String etag,
            String sha256,
            long sizeBytes,
            String effectiveAt) {
    }

    public record DeleteResult(
            String path,
            int deletedFiles,
            long revision,
            String effectiveAt) {
    }

    public record VersionRow(
            String versionId,
            String path,
            long revision,
            long entityVersion,
            String action,
            String objectKey,
            String etag,
            String sha256,
            long sizeBytes,
            String changeNote,
            String createdBy,
            long createdAtMs) {
    }

    public record DiffView(
            String path,
            String fromVersionId,
            String toVersionId,
            String fromContent,
            String toContent,
            int addedLines,
            int removedLines,
            List<String> unifiedDiff) {
    }

    public record MigrationItem(
            String scopeType,
            String scopeId,
            String path,
            long sizeBytes,
            String action) {
    }

    public record MigrationResult(
            String source,
            boolean dryRun,
            int imported,
            int skipped,
            List<MigrationItem> items,
            List<String> warnings) {
    }
}

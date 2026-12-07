package com.md.agentplatform.model.workspace.response;

import java.util.List;

/**
 * 工作区运行态文件的只读视图。
 *
 * <p>这里刻意没有保存、删除、版本和回滚字段。运行态文件由 Agent 框架维护，
 * 页面只负责回答“这个会话当时实际读到了什么”。
 */
public final class WorkspaceRuntimeViews {

    private WorkspaceRuntimeViews() {
    }

    /** 一个可查看运行态的会话。 */
    public record SessionRow(
            String sessionId,
            String userId,
            long runs,
            long lastActiveMs) {
    }

    /** 目录里的一项。所有条目都固定为只读。 */
    public record EntryRow(
            String name,
            String path,
            boolean directory,
            long sizeBytes,
            Long modifiedAtMs,
            boolean readOnly) {
    }

    public record DirectoryView(
            String agentName,
            String userId,
            String sessionId,
            String path,
            String source,
            String snapshotId,
            List<EntryRow> entries) {
    }

    public record FileView(
            String agentName,
            String userId,
            String sessionId,
            String path,
            String content,
            long sizeBytes,
            Long modifiedAtMs,
            String source,
            String snapshotId,
            boolean truncated,
            boolean readOnly) {
    }
}

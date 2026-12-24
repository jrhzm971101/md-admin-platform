package com.md.agentplatform.model.workspace.response;

import java.util.List;

/**
 * 代码审查（改动对照）只读视图。
 *
 * <p>数据来自运行态沙箱内 git 仓库与基线记录：基线在 Harness Agent 首次行动前捕获，
 * 之后用 baseSha 对工作区当前内容做 diff，因此能同时看到 Agent 已提交、未提交和未跟踪的改动。
 */
public final class WorkspaceCodeReviewViews {

    private WorkspaceCodeReviewViews() {
    }

    /** 一次 run 的改动摘要。{@code source} 为 LIVE_SANDBOX / TOS_CACHE / EMPTY。 */
    public record ChangesView(
            String agentName,
            String userId,
            String sessionId,
            String runId,
            String source,
            boolean truncated,
            String message,
            List<RepoChanges> repos) {

        public int totalFiles() {
            return repos == null ? 0 : repos.stream().mapToInt(repo -> repo.files().size()).sum();
        }

        public long totalAdditions() {
            return repos == null ? 0 : repos.stream()
                    .flatMap(repo -> repo.files().stream())
                    .mapToLong(FileChange::additions).sum();
        }

        public long totalDeletions() {
            return repos == null ? 0 : repos.stream()
                    .flatMap(repo -> repo.files().stream())
                    .mapToLong(FileChange::deletions).sum();
        }
    }

    public record RepoChanges(
            String name,
            String path,
            String branch,
            String baseSha,
            String headSha,
            int ahead,
            boolean pushed,
            boolean dirty,
            List<FileChange> files,
            List<CommitInfo> commits) {
    }

    public record FileChange(
            String path,
            String oldPath,
            String status,
            long additions,
            long deletions,
            boolean binary) {
    }

    public record CommitInfo(
            String sha,
            String shortSha,
            String message,
            String authorTime) {
    }

    public record FileDiffView(
            String agentName,
            String userId,
            String sessionId,
            String runId,
            String source,
            String repo,
            String path,
            String oldPath,
            String status,
            String oldContent,
            String newContent,
            String patch,
            long additions,
            long deletions,
            boolean binary,
            boolean truncated,
            String message) {
    }

    /** 会话内已记录基线的 run，供工作区「改动记录」切换。 */
    public record RunBaseline(
            String runId,
            long capturedAtMs,
            int repoCount) {
    }
}

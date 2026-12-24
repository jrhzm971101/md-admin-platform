package com.md.agentplatform.server.tool.git;

import com.md.agentplatform.server.agent.PlatformTool;
import io.agentscope.core.agent.RuntimeContext;
import io.agentscope.core.tool.Tool;
import io.agentscope.core.tool.ToolParam;
import org.springframework.stereotype.Component;

/**
 * 分支快照工作区创建工具。
 *
 * <p>名称保留 git-worktree-add 以兼容 Agent，但实现已改为 GitLab archive API 物化。
 * 每条分支使用独立目录，天然支持并行分析。
 */
@Component
@PlatformTool
public class GitWorktreeAdd extends AbstractWorktreeTool {

    public String add(
            String environment,
            String repoDir,
            String branch,
            String path,
            String force,
            String detach,
            String update) {
        return add(environment, repoDir, branch, path, force, detach, update, null);
    }

    @Tool(
            name = "git-worktree-add",
            description = """
                    为指定版本准备独立代码工作区。

                    Harness 有活动沙箱时，在沙箱 /workspace/code/<repo>/<branch> 执行真实 Git，
                    与 edit_file / execute / Maven / git-push 使用同一份隔离文件；没有本地改动时
                    会复用目录，update=true 会尝试快进更新。force=true 才会覆盖已有工作区。

                    参数:
                    - environment: GitLab 环境名
                    - repoDir: 仓库别名或沙箱工作区路径
                    - branch: 分支、标签或 commit SHA
                    - path: 可选分支工作区目录名，默认安全化后的 branch
                    - force: 是否允许覆盖已有目录
                    - detach: Git checkout 参数，保持兼容
                    - update: 复用已有分支时是否快进到远端最新
                    """
    )
    public String add(
            @ToolParam(name = "environment", description = "环境名（必填），如 cameroon-uat；GitLab 地址和鉴权信息从环境目录读取") String environment,
            @ToolParam(name = "repoDir", description = "仓库别名/基准目录/项目路径/ID（必填），如 lms") String repoDir,
            @ToolParam(name = "branch", description = "要获取的分支/标签/SHA（必填）") String branch,
            @ToolParam(name = "path", description = "工作区目录名（选填），默认 <branch>") String path,
            @ToolParam(name = "force", description = "是否覆盖已有目录（选填，默认 false）") String force,
            @ToolParam(name = "detach", description = "兼容旧参数；API 快照无需 detach") String detach,
            @ToolParam(name = "update", description = "是否刷新到远端最新 SHA（选填，默认 true）") String update,
            RuntimeContext runtimeContext
    ) {
        logger.info("git-worktree-add called, environment:{}, repoDir:{}, branch:{}, path:{}, force:{}, detach:{}, update:{}",
                environment, repoDir, branch, path, force, detach, update);

        if (!notBlank(environment)) {
            return "[git-worktree-add] 参数缺失: environment 必填";
        }
        if (!notBlank(repoDir)) {
            return "[git-worktree-add] 参数缺失: repoDir 必填";
        }
        if (!notBlank(branch)) {
            return "[git-worktree-add] 参数缺失: branch 必填";
        }

        try {
            boolean forceFlag = parseBool(force, false);
            boolean updateFlag = parseBool(update, true);
            if (sandboxActive(runtimeContext)) {
                SandboxGitService.CloneResult workspace = sandboxGitService.createWorkspace(
                        runtimeContext, environment, repoDir, branch, path, forceFlag, updateFlag);
                return "[git-worktree-add] ✅ 沙箱 Git 工作区已就绪: " + workspace.path()
                        + ", 分支: " + workspace.branch()
                        + ", 提交: " + GitlabWorkspaceManager.shortHash(workspace.commitSha())
                        + (workspace.created() ? "\n已在沙箱创建独立分支目录。"
                        : "\n复用已有目录，未覆盖本地修改。");
            }
            GitlabWorkspaceManager.Project project = resolveProject(environment, repoDir);
            String alias = resolveAlias(environment, repoDir, project);
            GitlabWorkspaceManager.Workspace workspace = workspaceManager.ensureWorkspace(
                    environment, project, alias, branch.trim(), path, updateFlag, forceFlag);

            StringBuilder message = new StringBuilder("[git-worktree-add] ✅ 工作区已就绪: ")
                    .append(workspace.path().toAbsolutePath())
                    .append(", 分支: ").append(workspace.branch())
                    .append(", 提交: ").append(GitlabWorkspaceManager.shortHash(workspace.commitSha()));
            if (workspace.stale()) {
                message.append("\n⚠️ 该目录已存在且落后远端；传 update=true 可刷新");
            } else if (workspace.created()) {
                message.append("\n已按最新 SHA 物化独立快照目录，可与其它分支目录并行分析。");
            } else {
                message.append("\n目录已是最新，直接复用。");
            }
            message.append("\n后续用 repoDir=").append(workspace.path().getParent().getFileName()).append("/").append(workspace.path().getFileName());
            message.append(" 读取该分支代码。");
            return message.toString();
        } catch (IllegalArgumentException e) {
            return "[git-worktree-add] ❌ " + e.getMessage();
        } catch (Exception e) {
            logger.error("git-worktree-add 异常, environment:{}, repoDir:{}, branch:{}, error:{}",
                    environment, repoDir, branch, e.getMessage(), e);
            return "[git-worktree-add] 创建失败: " + e.getMessage();
        }
    }
}

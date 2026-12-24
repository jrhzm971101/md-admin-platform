package com.md.agentplatform.server.tool.git;

import com.md.agentplatform.server.agent.PlatformTool;
import io.agentscope.core.agent.RuntimeContext;
import io.agentscope.core.tool.Tool;
import io.agentscope.core.tool.ToolParam;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;
import org.springframework.web.client.HttpStatusCodeException;

import java.util.ArrayList;
import java.util.List;

/**
 * GitLab API 推送工具。
 *
 * <p>工作区是无 .git 的 archive 快照。本工具比较工作区与物化基线，再通过 GitLab
 * Commits API 一次性创建远端提交并推进原分支，等价于对当前快照执行 add + commit + push。
 */
@Component
@PlatformTool
public class GitPush extends AbstractGitlabTool {

    private static final String TOOL = "git-push";
    private static final int MAX_RETURNED_CHANGES = 20;

    @Autowired
    private GitlabWorkspaceManager workspaceManager;

    @Autowired
    private SandboxGitService sandboxGitService;

    @Tool(
            name = TOOL,
            description = """
                    把代码工作区的改动提交并推送到其绑定的远端分支。

                    适用场景:
                    - 已在 git-clone / git-checkout / git-pull 得到的快照目录中新增、修改或删除文件
                    - 用户要求“提交并推送这些改动”“把工作区改动推到 GitLab 分支”

                    参数说明:
                    - environment: 环境名（必填），如 cameroon-uat；GitLab 地址和鉴权信息从环境目录的 gitlab 分组读取
                    - repoDir: 工作区别名/仓库分支目录/绝对路径（必填），如 lms、lms/feature-x
                    - message: 提交信息（必填），说明本次改动目的
                    - branch: 兼容其他 git 工具的目标分支（选填）；默认并只能使用工作区已绑定的真实分支

                    行为:
                    - Harness 沙箱模式：在 /workspace/code 内执行 git add -A / git commit / git push，
                      遵守 .gitignore；只允许推送到当前绑定的分支，绝不 force push
                    - 没有本地改动且没有待推送提交时返回“没有可推送改动”
                    - 非沙箱调用保持 GitLab Commits API 快照兼容模式

                    返回: 项目、分支、旧/新提交 SHA、变更数量及文件列表。

                    权限: token 需要 api 或 write_repository 写权限；只有 read_api/read_repository
                    时会收到 GitLab 403。
                    """
    )
    public String push(
            String environment,
            String repoDir,
            String message,
            String branch) {
        return push(environment, repoDir, message, branch, null);
    }

    public String push(
            @ToolParam(name = "environment", description = "环境名（必填），如 cameroon-uat；GitLab 地址和鉴权信息从环境目录读取") String environment,
            @ToolParam(name = "repoDir", description = "工作区别名、仓库分支目录或绝对路径（必填），如 lms 或 lms/master") String repoDir,
            @ToolParam(name = "message", description = "提交信息（必填），说明本次改动目的") String message,
            @ToolParam(name = "branch", description = "目标分支（选填）；默认且必须与工作区绑定分支一致") String branch,
            RuntimeContext runtimeContext
    ) {
        logger.info("git-push called, environment:{}, repoDir:{}, branch:{}", environment, repoDir, branch);

        if (!notBlank(environment)) {
            return "[git-push] 参数缺失: environment 必填";
        }
        if (!notBlank(repoDir)) {
            return "[git-push] 参数缺失: repoDir 必填";
        }
        if (!notBlank(message)) {
            return "[git-push] 参数缺失: message 必填";
        }

        try {
            if (sandboxGitService != null && sandboxGitService.active(runtimeContext)) {
                SandboxGitService.PushResult result = sandboxGitService.pushRepository(
                        runtimeContext, environment, repoDir, branch, message);
                if (!result.pushed()) {
                    return "[git-push] ✅ 没有可推送的改动，未创建空提交。分支: "
                            + result.branch() + ", 提交: "
                            + GitlabWorkspaceManager.shortHash(result.commitSha());
                }
                StringBuilder text = new StringBuilder("[git-push] ✅ 已通过沙箱 Git 推送: ")
                        .append(result.path())
                        .append(", 分支: ").append(result.branch())
                        .append(", 提交: ")
                        .append(GitlabWorkspaceManager.shortHash(result.previousCommitSha()))
                        .append(" -> ")
                        .append(GitlabWorkspaceManager.shortHash(result.commitSha()))
                        .append("\n变更: ").append(result.changes().size()).append(" 个文件");
                if (!result.changes().isEmpty()) {
                    List<String> shown = result.changes().subList(
                            0, Math.min(MAX_RETURNED_CHANGES, result.changes().size()));
                    text.append("\n文件: ").append(String.join("; ", shown));
                    int hidden = result.changes().size() - shown.size();
                    if (hidden > 0) {
                        text.append("; ... 另有 ").append(hidden).append(" 个文件");
                    }
                }
                return text.toString();
            }
            GitlabWorkspaceManager.PushResult result =
                    workspaceManager.push(environment, repoDir, branch, message);
            if (!result.pushed()) {
                return "[git-push] ✅ 没有可推送的改动，未创建空提交。项目: "
                        + result.project().pathWithNamespace()
                        + ", 分支: " + result.branch()
                        + ", 提交: " + GitlabWorkspaceManager.shortHash(result.commitSha());
            }

            int created = actionCount(result.changes(), GitlabPushPlan.CREATE);
            int updated = actionCount(result.changes(), GitlabPushPlan.UPDATE);
            int deleted = actionCount(result.changes(), GitlabPushPlan.DELETE);
            StringBuilder text = new StringBuilder("[git-push] ✅ 已通过 GitLab API 推送: ")
                    .append(result.project().pathWithNamespace())
                    .append(", 分支: ").append(result.branch())
                    .append(", 提交: ").append(GitlabWorkspaceManager.shortHash(result.previousCommitSha()))
                    .append(" -> ").append(GitlabWorkspaceManager.shortHash(result.commitSha()))
                    .append("\n变更: ").append(result.changes().size()).append(" 个文件")
                    .append("（新增 ").append(created)
                    .append("、修改 ").append(updated)
                    .append("、删除 ").append(deleted).append("）");

            List<String> files = new ArrayList<>();
            for (GitlabWorkspaceManager.PushResult.Change change : result.changes()) {
                if (files.size() >= MAX_RETURNED_CHANGES) {
                    break;
                }
                files.add(actionLabel(change.action()) + " " + change.path());
            }
            if (!files.isEmpty()) {
                text.append("\n文件: ").append(String.join("; ", files));
            }
            int hidden = result.changes().size() - files.size();
            if (hidden > 0) {
                text.append("; ... 另有 ").append(hidden).append(" 个文件");
            }
            return text.toString();
        } catch (HttpStatusCodeException e) {
            return describeHttpError(TOOL, e, "project/repository=" + repoDir + ", branch=" + branch);
        } catch (IllegalArgumentException | IllegalStateException e) {
            return "[git-push] ❌ " + e.getMessage();
        } catch (Exception e) {
            logger.error("git-push 异常, environment:{}, repoDir:{}, branch:{}, error:{}",
                    environment, repoDir, branch, e.getMessage(), e);
            return "[git-push] 推送失败: " + e.getMessage();
        }
    }

    private static int actionCount(List<GitlabWorkspaceManager.PushResult.Change> changes, String action) {
        return (int) changes.stream().filter(change -> action.equals(change.action())).count();
    }

    private static String actionLabel(String action) {
        return switch (action) {
            case GitlabPushPlan.CREATE -> "新增";
            case GitlabPushPlan.UPDATE -> "修改";
            case GitlabPushPlan.DELETE -> "删除";
            default -> action;
        };
    }
}

package com.md.agentplatform.server.tool.git;

import com.md.agentplatform.server.agent.PlatformTool;
import io.agentscope.core.agent.RuntimeContext;
import io.agentscope.core.tool.Tool;
import io.agentscope.core.tool.ToolParam;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;

/**
 * 分支快照准备工具。
 *
 * <p>checkout 不修改任何已有目录，而是把目标分支的最新 commit 物化到
 * gitlab.base-dir/<alias>/<branch>。因此多个分支天然是不同目录，可并行分析。
 */
@Component
@PlatformTool
public class GitCheckout extends AbstractGitTool {

    @Autowired
    private GitlabWorkspaceManager workspaceManager;

    @Autowired
    private SandboxGitService sandboxGitService;

    @Tool(
            name = "git-checkout",
            description = """
                    准备指定分支的独立代码工作区（沙箱内执行真实 Git）。

                    适用场景:
                    - 用户明确说"切换到 xx 分支"或"看一下 xx 分支的代码"
                    - 需要在保留其它分支目录的同时，获取该分支最新代码

                    参数说明:
                    - environment: 环境名（必填），如 cameroon-uat；GitLab 地址和鉴权信息从环境目录的 gitlab 分组读取
                    - repoDir: 已 git-clone 的别名/目录（必填），如 lms 或绝对工作区路径
                    - branch: 分支/标签/commit SHA（必填），如 main、develop、MTN-Feature/CDI

                    返回: 独立目录的绝对路径、分支、commit SHA。

                    说明:
                    - Harness 沙箱模式：在 /workspace/code/<alias>/<branch> 执行 git clone，分支目录相互隔离
                    - 同一分支目录已存在时复用，不覆盖本地修改
                    - 非沙箱调用保持 GitLab archive API 快照兼容模式
                    - 本工具不修改远端；branch 工作区可由 git-push 写回，tag/commit 为只读 detached HEAD
                    """
    )
    public String checkout(
            @ToolParam(name = "environment", description = "环境名（必填），如 cameroon-uat；GitLab 地址和鉴权信息从环境目录读取") String environment,
            @ToolParam(name = "instance", required = false, description = "环境分组实例编码（选填；该环境的分组绑定多个实例时必填，可先调用 list-environment-instances 查询）") String instance,
            @ToolParam(name = "repoDir", description = "已 git-clone 的别名/目录（必填），如 lms") String repoDir,
            @ToolParam(name = "branch", description = "分支/标签/commit SHA（必填），如 main、develop") String branch,
            RuntimeContext runtimeContext
    ) {
        logger.info("git-checkout called, environment:{}, repoDir:{}, branch:{}", environment, repoDir, branch);

        if (!notBlank(environment)) {
            return "[git-checkout] 参数缺失: environment 必填";
        }
        if (!notBlank(repoDir)) {
            return "[git-checkout] 参数缺失: repoDir 必填";
        }
        if (!notBlank(branch)) {
            return "[git-checkout] 参数缺失: branch 必填";
        }

        try {
            if (sandboxGitService != null && sandboxGitService.active(runtimeContext)) {
                SandboxGitService.CloneResult result = sandboxGitService.checkoutBranch(
                        runtimeContext, environment, repoDir, branch);
                return "[git-checkout] ✅ 沙箱分支工作区已就绪: " + result.path()
                        + ", 分支: " + result.branch()
                        + ", 提交: " + GitlabWorkspaceManager.shortHash(result.commitSha())
                        + ", 类型: " + result.refType()
                        + (result.reused() ? "（复用已有目录，未覆盖本地修改）" : "");
            }
            GitlabWorkspaceManager.Project project = workspaceManager.resolveProject(environment, repoDir);
            String alias = workspaceManager.aliasOf(environment, repoDir, project);
            GitlabWorkspaceManager.Workspace workspace =
                    workspaceManager.checkout(environment, project, alias, branch.trim());
            return "[git-checkout] ✅ 分支快照已就绪: " + workspace.path().toAbsolutePath()
                    + ", 分支: " + workspace.branch()
                    + ", 提交: " + GitlabWorkspaceManager.shortHash(workspace.commitSha())
                    + "\n后续用该目录读取代码；其它分支目录不受影响，可并行分析。";
        } catch (IllegalArgumentException e) {
            return "[git-checkout] ❌ " + e.getMessage();
        } catch (Exception e) {
            logger.error("git-checkout 异常, environment:{}, repoDir:{}, branch:{}, error:{}",
                    environment, repoDir, branch, e.getMessage(), e);
            return "[git-checkout] 创建快照失败: " + e.getMessage();
        }
    }
}

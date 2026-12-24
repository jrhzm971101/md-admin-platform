package com.md.agentplatform.server.tool.git;

import com.md.agentplatform.server.agent.PlatformTool;
import io.agentscope.core.agent.RuntimeContext;
import io.agentscope.core.tool.Tool;
import io.agentscope.core.tool.ToolParam;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;

import java.nio.file.Path;

/**
 * Git 仓库准备工具。
 *
 * <p>不再执行本地 git clone，而是通过 GitLab archive API 把指定 commit 的文件树
 * 物化到 gitlab.base-dir 下的独立目录。目录中没有 .git，但完整保留源码文件结构。
 */
@Component
@PlatformTool
public class GitClone extends AbstractGitTool {

    @Autowired
    private GitlabWorkspaceManager workspaceManager;

    @Autowired
    private SandboxGitService sandboxGitService;

    @Tool(
            name = "git-clone",
            description = """
                    拉取 GitLab 仓库到当前代码工作区。

                    适用场景:
                    - 用户说"克隆/拉取某个仓库的代码"
                    - 首次分析一个 GitLab 仓库，需要把某个分支下载到本地

                    参数说明:
                    - environment: 环境名（必填），如 cameroon-uat；GitLab 地址和鉴权信息从环境目录的 gitlab 分组读取
                    - repoUrl: GitLab 项目地址/路径/ID（必填），如
                      https://git.huojintech.com/mtn/lms.git、mtn/lms、1367
                    - repoDir: 仓库目录名/别名（必填），如 lms；沙箱模式放到 /workspace/code/lms/<branch>
                    - branch: 要物化的分支/标签/SHA（选填，默认项目默认分支）
                    - depth: 浅克隆深度（选填，默认 1；0 表示完整克隆；仅沙箱 Git 模式生效）

                    返回: 成功时返回绝对路径、分支、commit SHA、工作区类型。

                    说明:
                    - Harness 有活动沙箱时：在沙箱执行真实 git clone，保留 .git，代码位于 /workspace/code/<alias>/<branch>，
                      后续 edit_file / execute / Maven 编译 / git-push 都直接操作该目录
                    - 非沙箱调用：保持 GitLab archive API 快照兼容模式
                    - 本工具不修改远端；同一仓库不同分支目录相互隔离
                    """
    )
    public String clone(
            String environment,
            String repoUrl,
            String repoDir,
            String branch,
            String depth) {
        return clone(environment, repoUrl, repoDir, branch, depth, null);
    }

    public String clone(
            @ToolParam(name = "environment", description = "环境名（必填），如 cameroon-uat；GitLab 地址和鉴权信息从环境目录读取") String environment,
            @ToolParam(name = "repoUrl", description = "GitLab 项目地址/路径/ID（必填），如 https://git.huojintech.com/mtn/lms.git 或 mtn/lms") String repoUrl,
            @ToolParam(name = "repoDir", description = "本地目录名/别名（必填），如 lms，自动拼到 gitlab.base-dir 下") String repoDir,
            @ToolParam(name = "branch", description = "要物化的分支/标签/SHA（选填），默认项目默认分支") String branch,
            @ToolParam(name = "depth", description = "浅克隆深度（选填，默认 1；0 表示完整克隆；仅沙箱模式）") String depth,
            RuntimeContext runtimeContext
    ) {
        logger.info("git-clone called, environment:{}, repoUrl:{}, repoDir:{}, branch:{}, depth:{}",
                environment, repoUrl, repoDir, branch, depth);

        if (!notBlank(environment)) {
            return "[git-clone] 参数缺失: environment 必填";
        }
        if (!notBlank(repoUrl)) {
            return "[git-clone] 参数缺失: repoUrl 必填";
        }
        if (!notBlank(repoDir)) {
            return "[git-clone] 参数缺失: repoDir 必填";
        }

        try {
            if (sandboxGitService != null && sandboxGitService.active(runtimeContext)) {
                SandboxGitService.CloneResult result = sandboxGitService.cloneRepository(
                        runtimeContext, environment, repoUrl, repoDir, branch, depth);
                return "[git-clone] ✅ 沙箱 Git 工作区已就绪: " + result.path()
                        + ", 分支: " + result.branch()
                        + ", 提交: " + GitlabWorkspaceManager.shortHash(result.commitSha())
                        + ", 项目: " + result.project().pathWithNamespace()
                        + "\n代码位于沙箱工作区，保留 .git，可直接修改并用 execute 执行 Maven 编译。";
            }
            GitlabWorkspaceManager.Project project = workspaceManager.resolveProject(environment, repoUrl);
            Path raw = Path.of(repoDir.trim());
            String alias = GitlabWorkspaceManager.safeName(
                    raw.getFileName() == null ? repoDir : raw.getFileName().toString());
            GitlabWorkspaceManager.Workspace workspace =
                    workspaceManager.cloneBase(environment, project, alias, branch, false);
            return "[git-clone] ✅ 已创建 API 快照: " + workspace.path().toAbsolutePath()
                    + ", 分支: " + workspace.branch()
                    + ", 提交: " + GitlabWorkspaceManager.shortHash(workspace.commitSha())
                    + ", 项目: " + project.pathWithNamespace()
                    + "\n说明: 仓库目录为 " + workspace.path().getParent().toAbsolutePath()
                    + "，分支目录为其下的 " + workspace.path().getFileName() + "；目录由 GitLab archive API 物化，不含 .git；depth 参数已忽略。"
                    + "后续可直接用 filesystemTool 读取，或并行执行 git-worktree-add 获取其它分支。";
        } catch (IllegalArgumentException e) {
            return "[git-clone] ❌ " + e.getMessage();
        } catch (Exception e) {
            logger.error("git-clone 异常, environment:{}, repoUrl:{}, repoDir:{}, error:{}",
                    environment, repoUrl, repoDir, e.getMessage(), e);
            return "[git-clone] 创建失败: " + e.getMessage();
        }
    }
}

package com.md.agentplatform.server.tool.git;

import com.md.agentplatform.server.config.SandboxProperties;
import io.agentscope.core.agent.RuntimeContext;
import io.agentscope.harness.agent.sandbox.ExecResult;
import io.agentscope.harness.agent.sandbox.Sandbox;
import io.agentscope.harness.agent.sandbox.SandboxAcquireResult;
import io.agentscope.harness.agent.sandbox.SandboxFileTransfer;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.UUID;

/**
 * 在 Harness 沙箱内执行真实 Git 操作。
 *
 * <p>Harness 的代码工作区统一落在沙箱 {@code /workspace/code/<repo>/<branch>}，
 * 使 read_file / edit_file / execute / Maven 编译与 Git 看到同一份文件。GitLab 凭据只在
 * 平台服务端读取，通过 /tmp 下短期 GIT_ASKPASS 脚本传入，命令、模型参数和日志都不出现 token。
 */
@Service
public class SandboxGitService {

    private static final Logger log = LoggerFactory.getLogger(SandboxGitService.class);
    private static final int CLONE_TIMEOUT_SECONDS = 300;
    private static final int GIT_TIMEOUT_SECONDS = 180;
    private static final String ASKPASS_PREFIX = ".md-git-askpass-";

    private final GitlabWorkspaceManager workspaceManager;
    private final GitlabTokenProvider tokenProvider;
    private final SandboxProperties sandboxProperties;

    public SandboxGitService(
            GitlabWorkspaceManager workspaceManager,
            GitlabTokenProvider tokenProvider,
            SandboxProperties sandboxProperties) {
        this.workspaceManager = workspaceManager;
        this.tokenProvider = tokenProvider;
        this.sandboxProperties = sandboxProperties;
    }

    public boolean active(RuntimeContext runtimeContext) {
        SandboxAcquireResult acquired = acquire(runtimeContext);
        return acquired != null && acquired.getSandbox() != null && !acquired.isReleased();
    }

    public GitlabWorkspaceManager.Project resolveProject(
            RuntimeContext runtimeContext,
            String environment,
            String repoDir) {
        return resolveProjectFromSandboxOrRef(
                requireSandbox(runtimeContext), runtimeContext, environment, repoDir);
    }

    public CloneResult cloneRepository(
            RuntimeContext runtimeContext,
            String environment,
            String repoUrl,
            String repoDir,
            String branch,
            String depth) {
        Sandbox sandbox = requireSandbox(runtimeContext);
        GitlabWorkspaceManager.Project project =
                workspaceManager.resolveProject(environment, repoUrl);
        String requested = notBlank(branch) ? normalizeRef(branch) : project.defaultBranch();
        if (!notBlank(requested)) {
            throw new IllegalArgumentException("分支不能为空，且项目没有默认分支");
        }
        GitlabWorkspaceManager.RefCommit ref =
                workspaceManager.resolveRef(environment, project, requested);
        String alias = aliasFromRepoDir(repoDir, project);
        String codeRoot = codeRoot();
        String target = codeRoot + "/" + alias + "/" + GitlabWorkspaceManager.safeName(ref.name());
        try (GitSession session = openSession(runtimeContext, sandbox, environment)) {
            if (isGitWorkspace(session, target)) {
                String sha = revParse(session, target, "HEAD");
                return new CloneResult(project, currentBranch(session, target), sha, target,
                        ref.type(), false, true);
            }
            ensureParent(session, target);
            cloneInto(session, project, target, ref, parseDepth(depth));
            String sha = revParse(session, target, "HEAD");
            return new CloneResult(project, ref.name(), sha, target, ref.type(), true, false);
        }
    }

    public CloneResult checkoutBranch(
            RuntimeContext runtimeContext,
            String environment,
            String repoDir,
            String branch) {
        Sandbox sandbox = requireSandbox(runtimeContext);
        if (!notBlank(branch)) {
            throw new IllegalArgumentException("branch 不能为空");
        }
        GitlabWorkspaceManager.Project project = resolveProjectFromSandboxOrRef(
                sandbox, runtimeContext, environment, repoDir);
        GitlabWorkspaceManager.RefCommit ref =
                workspaceManager.resolveRef(environment, project, normalizeRef(branch));
        String alias = aliasFromRepoDir(repoDir, project);
        String target = codeRoot() + "/" + alias + "/" + GitlabWorkspaceManager.safeName(ref.name());
        try (GitSession session = openSession(runtimeContext, sandbox, environment)) {
            if (isGitWorkspace(session, target)) {
                return new CloneResult(project, currentBranch(session, target),
                        revParse(session, target, "HEAD"), target, ref.type(), false, true);
            }
            ensureParent(session, target);
            cloneInto(session, project, target, ref, 1);
            return new CloneResult(project, ref.name(), revParse(session, target, "HEAD"),
                    target, ref.type(), true, false);
        }
    }

    public CloneResult createWorkspace(
            RuntimeContext runtimeContext,
            String environment,
            String repoDir,
            String branch,
            String workspaceName,
            boolean force,
            boolean update) {
        Sandbox sandbox = requireSandbox(runtimeContext);
        if (!notBlank(branch)) {
            throw new IllegalArgumentException("branch 不能为空");
        }
        GitlabWorkspaceManager.Project project = resolveProjectFromSandboxOrRef(
                sandbox, runtimeContext, environment, repoDir);
        GitlabWorkspaceManager.RefCommit ref = workspaceManager.resolveRef(
                environment, project, normalizeRef(branch));
        String alias = aliasFromRepoDir(repoDir, project);
        String leaf = notBlank(workspaceName)
                ? safeLeaf(workspaceName, ref.name())
                : GitlabWorkspaceManager.safeName(ref.name());
        String target = codeRoot() + "/" + alias + "/" + leaf;

        try (GitSession session = openSession(runtimeContext, sandbox, environment)) {
            if (isGitWorkspace(session, target)) {
                String current = currentBranch(session, target);
                boolean sameRef = ref.name().equals(current)
                        || "detached".equals(current);
                if (!sameRef && !force) {
                    throw new IllegalArgumentException(
                            "目标目录已存在且绑定其它版本，设置 force=true 才会重建: " + target);
                }
                if (sameRef) {
                    if (update && !"detached".equals(current)) {
                        pullInSession(session, target, current);
                    }
                    return new CloneResult(project, current,
                            revParse(session, target, "HEAD"), target,
                            ref.type(), false, true);
                }
                runChecked(session, "rm -rf -- " + q(target),
                        GIT_TIMEOUT_SECONDS, "清理旧工作区失败");
            } else if (directoryExists(session, target)) {
                if (!force) {
                    throw new IllegalArgumentException(
                            "目标路径已存在但不是 Git 工作区，设置 force=true 才会覆盖: " + target);
                }
                runChecked(session, "rm -rf -- " + q(target),
                        GIT_TIMEOUT_SECONDS, "清理旧目录失败");
            }

            ensureParent(session, target);
            cloneInto(session, project, target, ref, 1);
            return new CloneResult(project, ref.name(), revParse(session, target, "HEAD"),
                    target, ref.type(), true, false);
        }
    }

    public List<WorkspaceInfo> listWorkspaces(
            RuntimeContext runtimeContext,
            String environment,
            String repoDir) {
        Sandbox sandbox = requireSandbox(runtimeContext);
        GitlabWorkspaceManager.Project project = resolveProjectFromSandboxOrRef(
                sandbox, runtimeContext, environment, repoDir);
        String alias = aliasFromRepoDir(repoDir, project);
        String repoRoot = codeRoot() + "/" + alias;
        List<WorkspaceInfo> workspaces = new ArrayList<>();
        try (GitSession session = new GitSession(runtimeContext, sandbox, null)) {
            ExecResult result = exec(session,
                    "find " + q(repoRoot)
                            + " -mindepth 1 -maxdepth 1 -type d -name .git"
                            + " -printf '%h\\n' 2>/dev/null | sort",
                    10);
            if (result == null || !result.ok()) {
                return workspaces;
            }
            for (String path : lines(result.stdout())) {
                if (!isGitWorkspace(session, path)) {
                    continue;
                }
                String branch = currentBranch(session, path);
                String sha = revParse(session, path, "HEAD");
                String dirty = trim(runRaw(session,
                        "git -C " + q(path) + " status --porcelain",
                        10).stdout());
                workspaces.add(new WorkspaceInfo(
                        path, branch, sha, !dirty.isBlank()));
            }
        }
        return workspaces;
    }

    public boolean removeWorkspace(
            RuntimeContext runtimeContext,
            String repoDir,
            String workspacePath,
            boolean force) {
        Sandbox sandbox = requireSandbox(runtimeContext);
        String target = resolveWorkspaceTarget(repoDir, workspacePath);
        try (GitSession session = new GitSession(runtimeContext, sandbox, null)) {
            if (!directoryExists(session, target)) {
                throw new IllegalArgumentException("沙箱内工作区不存在: " + target);
            }
            if (isGitWorkspace(session, target) && !force) {
                String dirty = trim(runRaw(session,
                        "git -C " + q(target) + " status --porcelain",
                        GIT_TIMEOUT_SECONDS).stdout());
                if (!dirty.isBlank()) {
                    throw new IllegalArgumentException(
                            "工作区有未提交改动，设置 force=true 才会删除: " + target);
                }
            }
            runChecked(session, "rm -rf -- " + q(target),
                    GIT_TIMEOUT_SECONDS, "删除沙箱工作区失败");
            return true;
        }
    }

    public List<String> pruneTempWorkspaces(
            RuntimeContext runtimeContext,
            String repoDir,
            boolean dryRun) {
        Sandbox sandbox = requireSandbox(runtimeContext);
        String candidate = absoluteCandidate(codeRoot(), repoDir);
        String root;
        try (GitSession lookup = new GitSession(runtimeContext, sandbox, null)) {
            root = directoryExists(lookup, candidate) ? candidate : codeRoot();
            String command = "find " + q(root)
                    + " -mindepth 1 -maxdepth 4 -mmin +10 -type d"
                    + " \\( -name '*.tmp-*' -o -name '*.old-*' \\) -print 2>/dev/null"
                    + " | sort";
            ExecResult found = exec(lookup, command, 30);
            List<String> items = found == null || !found.ok()
                    ? List.of() : lines(found.stdout());
            if (!dryRun && !items.isEmpty()) {
                for (String item : items) {
                    String validated = absoluteCandidate(codeRoot(), item);
                    if (validated.equals(codeRoot())
                            || Path.of(codeRoot()).relativize(Path.of(validated))
                            .getNameCount() < 2) {
                        throw new IllegalArgumentException(
                                "拒绝清理非分支工作区路径: " + item);
                    }
                    runChecked(lookup, "rm -rf -- " + q(validated),
                            GIT_TIMEOUT_SECONDS, "清理临时工作区失败");
                }
            }
            return items;
        }
    }

    public CloneResult checkoutExactCommit(
            RuntimeContext runtimeContext,
            String environment,
            GitlabWorkspaceManager.Project project,
            String repoDir,
            String commitSha,
            String workspaceName) {
        Sandbox sandbox = requireSandbox(runtimeContext);
        if (!notBlank(commitSha)) {
            throw new IllegalArgumentException("commitSha 不能为空");
        }
        String alias = aliasFromRepoDir(repoDir, project);
        String leaf = notBlank(workspaceName)
                ? safeLeaf(workspaceName, commitSha)
                : GitlabWorkspaceManager.safeName(commitSha);
        String target = codeRoot() + "/" + alias + "/" + leaf;
        GitlabWorkspaceManager.RefCommit ref = new GitlabWorkspaceManager.RefCommit(
                commitSha, commitSha, "", "commit");
        try (GitSession session = openSession(runtimeContext, sandbox, environment)) {
            if (isGitWorkspace(session, target)) {
                String existing = revParse(session, target, "HEAD");
                if (!commitSha.equalsIgnoreCase(existing)) {
                    throw new IllegalArgumentException(
                            "目标工作区已指向其它提交 " + existing + ": " + target);
                }
                return new CloneResult(project, "detached",
                        existing, target,
                        "commit", false, true);
            }
            if (directoryExists(session, target)) {
                throw new IllegalArgumentException(
                        "目标路径已存在但不是 Git 工作区: " + target);
            }
            ensureParent(session, target);
            cloneInto(session, project, target, ref, 1);
            return new CloneResult(project, "detached",
                    revParse(session, target, "HEAD"), target,
                    "commit", true, false);
        }
    }

    public PullResult pullRepository(
            RuntimeContext runtimeContext,
            String environment,
            String repoDir,
            String branch) {
        Sandbox sandbox = requireSandbox(runtimeContext);
        String target = resolveExistingWorkspace(sandbox, runtimeContext, repoDir, branch);
        try (GitSession session = openSession(runtimeContext, sandbox, environment)) {
            String current = requireBranch(session, target, "git-pull");
            if (notBlank(branch) && !current.equals(normalizeRef(branch))) {
                throw new IllegalArgumentException("目录当前绑定分支 " + current
                        + "，不能拉取到 " + normalizeRef(branch)
                        + "；请用 git-checkout 获取目标分支的独立目录");
            }
            String before = revParse(session, target, "HEAD");
            pullInSession(session, target, current);
            String after = revParse(session, target, "HEAD");
            return new PullResult(current, before, after, target, !before.equals(after));
        }
    }

    public PushResult pushRepository(
            RuntimeContext runtimeContext,
            String environment,
            String repoDir,
            String branch,
            String message) {
        Sandbox sandbox = requireSandbox(runtimeContext);
        String target = resolveExistingWorkspace(sandbox, runtimeContext, repoDir, branch);
        try (GitSession session = openSession(runtimeContext, sandbox, environment)) {
            String current = requireBranch(session, target, "git-push");
            if (notBlank(branch) && !current.equals(normalizeRef(branch))) {
                throw new IllegalArgumentException("目录当前绑定分支 " + current
                        + "，不能直接推送到 " + normalizeRef(branch));
            }
            String before = revParse(session, target, "HEAD");
            runChecked(session, "git -C " + q(target) + " add -A",
                    GIT_TIMEOUT_SECONDS, "暂存改动失败");
            String staged = trim(runChecked(session,
                    "git -C " + q(target) + " diff --cached --name-status",
                    GIT_TIMEOUT_SECONDS, "读取暂存改动失败"));
            boolean committed = false;
            if (!staged.isBlank()) {
                runChecked(session,
                        "git -C " + q(target) + " -c user.name='MD Agent'"
                                + " -c user.email='md-agent@local' commit -m " + q(message.trim()),
                        GIT_TIMEOUT_SECONDS, "创建提交失败");
                committed = true;
            }
            String afterCommit = revParse(session, target, "HEAD");
            String ahead = trim(runRaw(session,
                    "git -C " + q(target) + " rev-list --count @{u}..HEAD",
                    GIT_TIMEOUT_SECONDS).stdout());
            boolean hasUnpushed = !ahead.isBlank() && !"0".equals(ahead);
            if (!hasUnpushed && !committed) {
                return new PushResult(current, before, before, target, false, List.of());
            }
            runChecked(session,
                    "git -C " + q(target) + " push origin HEAD:refs/heads/" + q(current),
                    GIT_TIMEOUT_SECONDS, "推送到 GitLab 失败");
            List<String> changes = parseChanges(staged);
            return new PushResult(current, before, afterCommit, target, true, changes);
        }
    }

    private GitSession openSession(
            RuntimeContext runtimeContext,
            Sandbox sandbox,
            String environment) {
        if (!(sandbox instanceof SandboxFileTransfer transfer)) {
            throw new IllegalStateException("当前沙箱不支持文件传输，无法注入 Git 凭据");
        }
        GitlabAccess access = tokenProvider.access(environment);
        // Native SandboxFileTransfer only accepts paths under the workspace file API root.
        // Keep the short-lived helper beside the workspace and always remove it in close().
        String path = codeRoot() + "/" + ASKPASS_PREFIX
                + UUID.randomUUID().toString().replace("-", "") + ".sh";
        String script = """
                #!/bin/sh
                case "$1" in
                  *Username*|*username*) printf '%%s\\n' 'oauth2' ;;
                  *) printf '%%s\\n' %s ;;
                esac
                """.formatted(singleQuote(access.token()));
        try {
            if (!transfer.supportsFileTransfer(path)) {
                throw new IllegalStateException(
                        "当前沙箱文件接口不支持工作区凭据助手路径: " + path);
            }
            transfer.uploadFile(path, script.getBytes(StandardCharsets.UTF_8));
            ExecResult chmod = sandbox.exec(
                    runtimeContext, "chmod 700 -- " + q(path), 10);
            if (chmod == null || !chmod.ok()) {
                throw new IllegalStateException("初始化 Git 凭据助手失败");
            }
        } catch (Exception error) {
            throw new IllegalStateException("初始化 Git 凭据助手失败", error);
        }
        return new GitSession(runtimeContext, sandbox, path);
    }

    private void pullInSession(GitSession session, String target, String branch) {
        runChecked(session, "git -C " + q(target) + " fetch origin " + q(branch),
                GIT_TIMEOUT_SECONDS, "拉取远端分支失败");
        ExecResult merge = run(session,
                "git -C " + q(target) + " merge --ff-only FETCH_HEAD",
                GIT_TIMEOUT_SECONDS);
        if (merge != null && merge.ok()) {
            return;
        }
        if ("true".equals(trim(runChecked(session,
                "git -C " + q(target) + " rev-parse --is-shallow-repository",
                GIT_TIMEOUT_SECONDS, "判断浅克隆失败")))) {
            runChecked(session,
                    "git -C " + q(target) + " fetch --unshallow origin " + q(branch),
                    CLONE_TIMEOUT_SECONDS, "补全浅克隆历史失败");
            runChecked(session,
                    "git -C " + q(target) + " merge --ff-only FETCH_HEAD",
                    GIT_TIMEOUT_SECONDS, "快进合并失败");
            return;
        }
        throw new IllegalStateException(
                "本地工作区无法快进更新，请先提交或清理本地改动: "
                        + brief(merge == null ? "" : merge.combinedOutput()));
    }

    private void cloneInto(
            GitSession session,
            GitlabWorkspaceManager.Project project,
            String target,
            GitlabWorkspaceManager.RefCommit ref,
            int depth) {
        String url = authenticatedRepositoryUrl(project);
        String depthArg = depth > 0 ? " --depth " + depth : "";
        if ("commit".equals(ref.type())) {
            runChecked(session, "mkdir -p -- " + q(target), 10, "创建代码目录失败");
            runChecked(session, "git -C " + q(target) + " init",
                    GIT_TIMEOUT_SECONDS, "初始化仓库失败");
            runChecked(session, "git -C " + q(target) + " remote add origin " + q(url),
                    GIT_TIMEOUT_SECONDS, "设置远端地址失败");
            runChecked(session,
                    "git -C " + q(target) + " fetch" + depthArg
                            + " origin " + q(ref.commitId()),
                    CLONE_TIMEOUT_SECONDS, "拉取指定提交失败");
            runChecked(session, "git -C " + q(target) + " checkout --detach FETCH_HEAD",
                    GIT_TIMEOUT_SECONDS, "切换指定提交失败");
            return;
        }
        runChecked(session,
                "git clone --branch " + q(ref.name()) + " --single-branch" + depthArg
                        + " -- " + q(url) + " " + q(target),
                CLONE_TIMEOUT_SECONDS, "克隆仓库失败");
    }

    private String resolveExistingWorkspace(
            Sandbox sandbox,
            RuntimeContext ctx,
            String repoDir,
            String branchHint) {
        String codeRoot = codeRoot();
        String candidate = absoluteCandidate(codeRoot, repoDir);
        try (GitSession session = new GitSession(ctx, sandbox, null)) {
            if (isGitWorkspace(session, candidate)) {
                return candidate;
            }
            if (notBlank(branchHint)) {
                String hinted = candidate + "/" + GitlabWorkspaceManager.safeName(normalizeRef(branchHint));
                if (isGitWorkspace(session, hinted)) {
                    return hinted;
                }
            }
            ExecResult listed = exec(session,
                    "find " + q(candidate) + " -mindepth 2 -maxdepth 2 -type d -name .git"
                            + " -printf '%h\\n' 2>/dev/null | sort",
                    10);
            List<String> repos = lines(listed == null ? "" : listed.stdout());
            if (repos.size() == 1) {
                return repos.get(0);
            }
            if (repos.size() > 1) {
                throw new IllegalArgumentException("该仓库下有多个分支目录，请指定 repoDir=<别名>/<分支>: "
                        + candidate);
            }
            throw new IllegalArgumentException("沙箱内未找到代码工作区: " + candidate
                    + "，请先执行 git-clone");
        }
    }

    private GitlabWorkspaceManager.Project resolveProjectFromSandboxOrRef(
            Sandbox sandbox,
            RuntimeContext ctx,
            String environment,
            String repoDir) {
        try {
            return workspaceManager.resolveProject(environment, repoDir);
        } catch (IllegalArgumentException ignored) {
            String candidate = absoluteCandidate(codeRoot(), repoDir);
            String root;
            try (GitSession lookup = new GitSession(ctx, sandbox, null)) {
                ExecResult listed = exec(lookup,
                        "find " + q(candidate) + " -mindepth 2 -maxdepth 2 -type d -name .git"
                                + " -printf '%h\\n' 2>/dev/null | sort | head -1",
                        10);
                root = listed == null ? "" : trim(listed.stdout());
            }
            if (!root.isBlank()) {
                try (GitSession session = new GitSession(ctx, sandbox, null)) {
                    String remote = trim(runChecked(session,
                            "git -C " + q(root) + " remote get-url origin",
                            GIT_TIMEOUT_SECONDS, "读取沙箱仓库远端地址失败"));
                    return workspaceManager.resolveProject(environment, remote);
                } catch (RuntimeException error) {
                    throw new IllegalArgumentException(
                            "无法从沙箱仓库解析 GitLab 项目: " + repoDir, error);
                }
            }
            throw new IllegalArgumentException(
                    "无法从参数解析 GitLab 项目，且沙箱内没有已克隆仓库: " + repoDir);
        }
    }

    private static boolean isGitWorkspace(GitSession session, String directory) {
        ExecResult result = exec(session,
                "test -d " + q(directory + "/.git") + " && echo yes || echo no",
                10);
        return result != null && result.ok() && "yes".equals(result.stdout().trim());
    }

    private static boolean directoryExists(GitSession session, String directory) {
        ExecResult result = exec(session,
                "test -d " + q(directory) + " && echo yes || echo no",
                10);
        return result != null && result.ok() && "yes".equals(result.stdout().trim());
    }

    private static String currentBranch(GitSession session, String directory) {
        ExecResult result = exec(session,
                "git -C " + q(directory) + " symbolic-ref --short -q HEAD || true",
                10);
        String branch = result == null || result.stdout() == null ? "" : result.stdout().trim();
        return branch.isBlank() ? "detached" : branch;
    }

    private static String requireBranch(
            GitSession session,
            String directory,
            String operation) {
        String branch = currentBranch(session, directory);
        if ("detached".equals(branch)) {
            throw new IllegalArgumentException(
                    "当前是 detached HEAD 快照，不能执行 " + operation);
        }
        return branch;
    }

    private static String revParse(GitSession session, String directory, String revision) {
        return trim(runChecked(session,
                "git -C " + q(directory) + " rev-parse " + q(revision),
                GIT_TIMEOUT_SECONDS, "读取 Git 提交失败"));
    }

    private static void ensureParent(GitSession session, String target) {
        int slash = target.lastIndexOf('/');
        if (slash > 0) {
            runChecked(session,
                    "mkdir -p -- " + q(target.substring(0, slash)),
                    10, "创建代码目录失败");
        }
    }

    private static ExecResult run(GitSession session, String gitCommand, int timeout) {
        // C locale may make Git reject UTF-8 paths during checkout (common in Chinese repositories).
        String cmd = "LC_ALL=C.UTF-8 GIT_TERMINAL_PROMPT=0 GIT_ASKPASS_REQUIRE=force GIT_ASKPASS="
                + q(session.askpassPath) + " " + gitCommand;
        return exec(session, cmd, timeout);
    }

    private static ExecResult exec(GitSession session, String command, int timeout) {
        try {
            return session.sandbox.exec(session.runtimeContext, command, timeout);
        } catch (Exception error) {
            throw new IllegalStateException("执行 Git 命令失败: " + error.getMessage(), error);
        }
    }

    private static ExecResult runRaw(GitSession session, String gitCommand, int timeout) {
        ExecResult result = run(session, gitCommand, timeout);
        return result == null ? new ExecResult(1, "", "sandbox exec returned null", false) : result;
    }

    private static String runChecked(
            GitSession session,
            String gitCommand,
            int timeout,
            String message) {
        ExecResult result = run(session, gitCommand, timeout);
        if (result == null || !result.ok()) {
            throw new IllegalStateException(message + ": "
                    + brief(result == null ? "sandbox exec returned null" : result.combinedOutput()));
        }
        return result.stdout() == null ? "" : result.stdout();
    }

    private String codeRoot() {
        String root = sandboxProperties == null ? "/workspace" : sandboxProperties.getWorkspaceRoot();
        if (!notBlank(root)) {
            root = "/workspace";
        }
        root = root.trim();
        while (root.length() > 1 && root.endsWith("/")) {
            root = root.substring(0, root.length() - 1);
        }
        return root + "/code";
    }

    private String absoluteCandidate(String codeRoot, String repoDir) {
        String value = repoDir == null ? "" : repoDir.trim();
        if (!notBlank(value)) {
            throw new IllegalArgumentException("repoDir 不能为空");
        }
        Path raw = Path.of(value);
        Path root = Path.of(codeRoot).normalize();
        Path candidate = raw.isAbsolute()
                ? raw.normalize()
                : root.resolve(value).normalize();
        if (!candidate.startsWith(root)) {
            throw new IllegalArgumentException("repoDir 必须位于沙箱代码目录 " + codeRoot + " 下");
        }
        return candidate.toString().replace('\\', '/');
    }

    private String resolveWorkspaceTarget(String repoDir, String workspacePath) {
        String root = codeRoot();
        String value = workspacePath == null ? "" : workspacePath.trim();
        if (!notBlank(value)) {
            throw new IllegalArgumentException("path 不能为空");
        }
        Path raw = Path.of(value);
        Path target;
        if (raw.isAbsolute()) {
            target = raw.normalize();
        } else if (value.contains("/") || value.contains("\\")) {
            target = Path.of(root).resolve(raw).normalize();
        } else {
            String repo = repoDir == null ? "" : repoDir.replace('\\', '/');
            if (repo.startsWith(root + "/")) {
                repo = repo.substring(root.length() + 1);
            }
            String alias = repo.split("/")[0];
            if (!notBlank(alias)) {
                throw new IllegalArgumentException("repoDir 不能为空");
            }
            target = Path.of(root).resolve(alias).resolve(raw).normalize();
        }
        Path code = Path.of(root).normalize();
        if (!target.startsWith(code) || target.equals(code)
                || code.relativize(target).getNameCount() < 2) {
            throw new IllegalArgumentException(
                    "path 必须是沙箱 " + root
                            + "/<仓库>/<工作区> 下的分支目录");
        }
        return target.toString().replace('\\', '/');
    }

    private static String aliasFromRepoDir(
            String repoDir,
            GitlabWorkspaceManager.Project project) {
        String value = repoDir == null ? "" : repoDir.trim().replace('\\', '/');
        if (value.endsWith("/")) {
            value = value.substring(0, value.length() - 1);
        }
        if (value.isBlank()) {
            return GitlabWorkspaceManager.safeName(lastSegment(project.pathWithNamespace()));
        }
        if (value.startsWith("/workspace/code/")) {
            String relative = value.substring("/workspace/code/".length());
            return GitlabWorkspaceManager.safeName(relative.split("/")[0]);
        }
        if (value.contains("/")) {
            return GitlabWorkspaceManager.safeName(value.split("/")[0]);
        }
        return GitlabWorkspaceManager.safeName(value);
    }

    private static String safeLeaf(String raw, String fallback) {
        String value = notBlank(raw) ? raw.trim() : fallback;
        String leaf = GitlabWorkspaceManager.safeName(value);
        if (!notBlank(leaf) || ".".equals(leaf) || "..".equals(leaf)) {
            throw new IllegalArgumentException("工作区目录名不合法");
        }
        return leaf;
    }

    private static String authenticatedRepositoryUrl(GitlabWorkspaceManager.Project project) {
        String raw = notBlank(project.httpUrlToRepo())
                ? project.httpUrlToRepo()
                : project.webUrl() + ".git";
        if (raw.regionMatches(true, 0, "http://", 0, "http://".length())) {
            // Never send GIT_ASKPASS credentials over plaintext. GitLab deployments that
            // advertise an HTTP clone URL normally redirect the same host to HTTPS.
            return "https://" + raw.substring("http://".length());
        }
        return raw;
    }

    private static String lastSegment(String value) {
        if (!notBlank(value)) {
            return "repo";
        }
        String normalized = value.replace('\\', '/');
        int slash = normalized.lastIndexOf('/');
        return slash < 0 ? normalized : normalized.substring(slash + 1);
    }

    private static int parseDepth(String raw) {
        if (!notBlank(raw)) {
            return 1;
        }
        try {
            int value = Integer.parseInt(raw.trim());
            if (value <= 0) {
                return 0;
            }
            return Math.min(value, 1000);
        } catch (NumberFormatException error) {
            throw new IllegalArgumentException("depth 必须是整数");
        }
    }

    private static String normalizeRef(String raw) {
        String value = raw == null ? "" : raw.trim();
        return value.startsWith("origin/") ? value.substring("origin/".length()) : value;
    }

    private static List<String> parseChanges(String staged) {
        List<String> changes = new ArrayList<>();
        for (String line : lines(staged)) {
            String normalized = line.replace('\t', ' ').replaceAll("\\s+", " ").trim();
            if (!normalized.isBlank()) {
                changes.add(normalized);
            }
        }
        return changes;
    }

    private static List<String> lines(String value) {
        if (value == null || value.isBlank()) {
            return List.of();
        }
        return value.lines().map(String::trim).filter(line -> !line.isBlank()).toList();
    }

    private static String brief(String output) {
        String value = output == null ? "" : output.replaceAll("\\s+", " ").trim();
        return value.length() <= 500 ? value : value.substring(0, 500) + "...";
    }

    private static String trim(String value) {
        return value == null ? "" : value.trim();
    }

    private static boolean notBlank(String value) {
        return value != null && !value.isBlank();
    }

    private static String q(String value) {
        return singleQuote(value == null ? "" : value);
    }

    private static String singleQuote(String value) {
        return "'" + (value == null ? "" : value.replace("'", "'\"'\"'")) + "'";
    }

    private Sandbox requireSandbox(RuntimeContext runtimeContext) {
        SandboxAcquireResult acquired = acquire(runtimeContext);
        if (acquired == null || acquired.getSandbox() == null || acquired.isReleased()) {
            throw new IllegalStateException("当前没有活动中的 Harness 沙箱");
        }
        return acquired.getSandbox();
    }

    private static SandboxAcquireResult acquire(RuntimeContext runtimeContext) {
        return runtimeContext == null ? null : runtimeContext.get(SandboxAcquireResult.class);
    }

    public record CloneResult(
            GitlabWorkspaceManager.Project project,
            String branch,
            String commitSha,
            String path,
            String refType,
            boolean created,
            boolean reused) {
    }

    public record WorkspaceInfo(
            String path,
            String branch,
            String commitSha,
            boolean dirty) {
    }

    public record PullResult(
            String branch,
            String previousCommitSha,
            String commitSha,
            String path,
            boolean updated) {
    }

    public record PushResult(
            String branch,
            String previousCommitSha,
            String commitSha,
            String path,
            boolean pushed,
            List<String> changes) {
    }

    private static final class GitSession implements AutoCloseable {

        private final RuntimeContext runtimeContext;
        private final Sandbox sandbox;
        private final String askpassPath;

        private GitSession(RuntimeContext runtimeContext, Sandbox sandbox, String askpassPath) {
            this.runtimeContext = runtimeContext;
            this.sandbox = sandbox;
            this.askpassPath = askpassPath;
        }

        @Override
        public void close() {
            if (askpassPath == null) {
                return;
            }
            try {
                sandbox.exec(runtimeContext, "rm -f -- " + q(askpassPath), 5);
            } catch (Exception error) {
                log.debug("[SandboxGit] 清理临时凭据助手失败: {}", error.getClass().getSimpleName());
            }
        }
    }
}

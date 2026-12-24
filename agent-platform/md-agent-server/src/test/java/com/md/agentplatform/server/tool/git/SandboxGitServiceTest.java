package com.md.agentplatform.server.tool.git;

import com.md.agentplatform.server.config.SandboxProperties;
import io.agentscope.core.agent.RuntimeContext;
import io.agentscope.harness.agent.sandbox.ExecResult;
import io.agentscope.harness.agent.sandbox.Sandbox;
import io.agentscope.harness.agent.sandbox.SandboxAcquireResult;
import io.agentscope.harness.agent.sandbox.SandboxFileTransfer;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;
import static org.mockito.Mockito.withSettings;

class SandboxGitServiceTest {

    private static final String TOKEN = "glpat-test-secret";
    private static final String OLD_SHA = "1111111111111111111111111111111111111111";
    private static final String NEW_SHA = "2222222222222222222222222222222222222222";

    @Test
    void cloneUsesRealGitInSandboxAndKeepsTokenOutOfCommands() throws Exception {
        Sandbox sandbox = sandbox();
        SandboxFileTransfer transfer = (SandboxFileTransfer) sandbox;
        Map<String, byte[]> uploads = new LinkedHashMap<>();
        List<String> commands = new ArrayList<>();
        doAnswer(invocation -> {
            uploads.put(invocation.getArgument(0), invocation.getArgument(1));
            return null;
        }).when(transfer).uploadFile(anyString(), any(byte[].class));
        when(sandbox.exec(any(RuntimeContext.class), anyString(), anyInt()))
                .thenAnswer(invocation -> {
                    String command = invocation.getArgument(1);
                    commands.add(command);
                    if (command.contains("test -d")) return ok("no\n");
                    if (command.contains("rev-parse 'HEAD'")) return ok(OLD_SHA + "\n");
                    return ok("");
                });

        GitlabWorkspaceManager manager = mock(GitlabWorkspaceManager.class);
        when(manager.resolveProject("test-env", "1367")).thenReturn(project());
        when(manager.resolveRef("test-env", project(), "master")).thenReturn(
                new GitlabWorkspaceManager.RefCommit("master", OLD_SHA,
                        "2026-12-24T00:00:00Z", "branch"));
        SandboxGitService service = service(manager, sandbox);

        SandboxGitService.CloneResult result = service.cloneRepository(
                context(sandbox), "test-env", "1367", "lms", "master", "");

        assertTrue(result.created());
        assertEquals("/workspace/code/lms/master", result.path());
        assertEquals(OLD_SHA, result.commitSha());
        assertTrue(commands.stream().anyMatch(command ->
                command.contains("git clone --branch 'master' --single-branch --depth 1")));
        assertTrue(commands.stream().anyMatch(command ->
                command.contains("'https://git.example.com/mtn/lms.git'")));
        assertTrue(commands.stream().noneMatch(command ->
                command.contains("'http://git.example.com/mtn/lms.git'")),
                "带 GIT_ASKPASS 的克隆不得降级为明文 HTTP");
        assertTrue(commands.stream().allMatch(command ->
                !command.contains("LC_ALL=C ") && (!command.contains("git clone")
                        || command.contains("LC_ALL=C.UTF-8 "))),
                "沙箱 Git 必须使用 UTF-8 locale，避免中文路径检出失败");
        assertTrue(commands.stream().noneMatch(command -> command.contains(TOKEN)));
        String script = uploads.entrySet().stream()
                .filter(entry -> entry.getKey().endsWith(".sh"))
                .map(entry -> new String(entry.getValue()))
                .findFirst()
                .orElseThrow();
        assertTrue(script.contains(TOKEN));
        assertTrue(commands.stream().anyMatch(command ->
                command.startsWith("rm -f -- '/workspace/code/.md-git-askpass-")));
    }

    @Test
    void pushCommitsAndPushesCurrentSandboxBranch() throws Exception {
        Sandbox sandbox = sandbox();
        Map<String, byte[]> uploads = new LinkedHashMap<>();
        List<String> commands = new ArrayList<>();
        doAnswer(invocation -> {
            uploads.put(invocation.getArgument(0), invocation.getArgument(1));
            return null;
        }).when((SandboxFileTransfer) sandbox).uploadFile(anyString(), any(byte[].class));
        AtomicInteger revParses = new AtomicInteger();
        when(sandbox.exec(any(RuntimeContext.class), anyString(), anyInt()))
                .thenAnswer(invocation -> {
                    String command = invocation.getArgument(1);
                    commands.add(command);
                    if (command.contains("test -d")) return ok("yes\n");
                    if (command.contains("symbolic-ref")) return ok("master\n");
                    if (command.contains("rev-parse 'HEAD'")) {
                        return ok((revParses.getAndIncrement() == 0 ? OLD_SHA : NEW_SHA) + "\n");
                    }
                    if (command.contains("diff --cached --name-status")) {
                        return ok("M\tsrc/Main.java\nA\tREADME.md\n");
                    }
                    if (command.contains("rev-list --count @{u}..HEAD")) return ok("1\n");
                    return ok("");
                });
        SandboxGitService service = service(mock(GitlabWorkspaceManager.class), sandbox);

        SandboxGitService.PushResult result = service.pushRepository(
                context(sandbox), "test-env", "lms/master", null, "feat: sandbox git");

        assertTrue(result.pushed());
        assertEquals(OLD_SHA, result.previousCommitSha());
        assertEquals(NEW_SHA, result.commitSha());
        assertEquals(List.of("M src/Main.java", "A README.md"), result.changes());
        assertTrue(commands.stream().anyMatch(command ->
                command.contains("commit -m 'feat: sandbox git'")));
        assertTrue(commands.stream().anyMatch(command ->
                command.contains("push origin HEAD:refs/heads/'master'")));
        assertTrue(commands.stream().noneMatch(command -> command.contains(TOKEN)));
        assertFalse(uploads.isEmpty());
    }

    @Test
    void pullFastForwardsShallowCloneAfterUnshallowFallback() throws Exception {
        Sandbox sandbox = sandbox();
        List<String> commands = new ArrayList<>();
        AtomicInteger revParses = new AtomicInteger();
        when(sandbox.exec(any(RuntimeContext.class), anyString(), anyInt()))
                .thenAnswer(invocation -> {
                    String command = invocation.getArgument(1);
                    commands.add(command);
                    if (command.contains("test -d")) return ok("yes\n");
                    if (command.contains("symbolic-ref")) return ok("master\n");
                    if (command.contains("rev-parse 'HEAD'")) {
                        return ok((revParses.getAndIncrement() == 0 ? OLD_SHA : NEW_SHA) + "\n");
                    }
                    if (command.contains("merge --ff-only FETCH_HEAD") && commands.stream()
                            .filter(item -> item.contains("merge --ff-only FETCH_HEAD")).count() == 1) {
                        return new ExecResult(1, "", "not fast-forward", false);
                    }
                    if (command.contains("--is-shallow-repository")) return ok("true\n");
                    return ok("");
                });
        SandboxGitService service = service(mock(GitlabWorkspaceManager.class), sandbox);

        SandboxGitService.PullResult result = service.pullRepository(
                context(sandbox), "test-env", "lms/master", null);

        assertTrue(result.updated());
        assertTrue(commands.stream().anyMatch(command -> command.contains("fetch --unshallow")));
    }

    @Test
    void worktreeAddCreatesIsolatedDirectoryInSandbox() throws Exception {
        Sandbox sandbox = sandbox();
        List<String> commands = new ArrayList<>();
        when(sandbox.exec(any(RuntimeContext.class), anyString(), anyInt()))
                .thenAnswer(invocation -> {
                    String command = invocation.getArgument(1);
                    commands.add(command);
                    if (command.contains("test -d")) return ok("no\n");
                    if (command.contains("rev-parse 'HEAD'")) return ok(OLD_SHA + "\n");
                    return ok("");
                });
        GitlabWorkspaceManager manager = mock(GitlabWorkspaceManager.class);
        when(manager.resolveProject("test-env", "lms")).thenReturn(project());
        when(manager.resolveRef("test-env", project(), "feature/x")).thenReturn(
                new GitlabWorkspaceManager.RefCommit(
                        "feature/x", OLD_SHA, "2026-12-24T00:00:00Z", "branch"));
        SandboxGitService service = service(manager, sandbox);

        SandboxGitService.CloneResult result = service.createWorkspace(
                context(sandbox), "test-env", "lms", "feature/x",
                "feature-x", false, true);

        assertEquals("/workspace/code/lms/feature-x", result.path());
        assertTrue(result.created());
        assertTrue(commands.stream().anyMatch(command ->
                command.contains("git clone --branch 'feature/x' --single-branch --depth 1")));
        assertTrue(commands.stream().noneMatch(command -> command.contains("/workspace/code/lms/feature/x")));
    }

    @Test
    void pipelineCheckoutFetchesExactCommitIntoDetachedSandboxWorkspace() throws Exception {
        Sandbox sandbox = sandbox();
        List<String> commands = new ArrayList<>();
        when(sandbox.exec(any(RuntimeContext.class), anyString(), anyInt()))
                .thenAnswer(invocation -> {
                    String command = invocation.getArgument(1);
                    commands.add(command);
                    if (command.contains("test -d")) return ok("no\n");
                    if (command.contains("rev-parse 'HEAD'")) return ok(NEW_SHA + "\n");
                    return ok("");
                });
        SandboxGitService service = service(mock(GitlabWorkspaceManager.class), sandbox);

        SandboxGitService.CloneResult result = service.checkoutExactCommit(
                context(sandbox), "test-env", project(), "lms", NEW_SHA, "pipeline-109478");

        assertEquals("/workspace/code/lms/pipeline-109478", result.path());
        assertEquals("detached", result.branch());
        assertTrue(commands.stream().anyMatch(command ->
                command.contains("fetch --depth 1 origin '" + NEW_SHA + "'")));
        assertTrue(commands.stream().anyMatch(command ->
                command.contains("checkout --detach FETCH_HEAD")));
    }

    @Test
    void removeRefusesDirtyWorkspaceWithoutForce() throws Exception {
        Sandbox sandbox = sandbox();
        List<String> commands = new ArrayList<>();
        when(sandbox.exec(any(RuntimeContext.class), anyString(), anyInt()))
                .thenAnswer(invocation -> {
                    String command = invocation.getArgument(1);
                    commands.add(command);
                    if (command.contains("test -d")) return ok("yes\n");
                    if (command.contains("status --porcelain")) return ok(" M src/Main.java\n");
                    return ok("");
                });
        SandboxGitService service = service(mock(GitlabWorkspaceManager.class), sandbox);

        assertThrows(IllegalArgumentException.class, () -> service.removeWorkspace(
                context(sandbox), "lms", "lms/feature-x", false));
        assertTrue(commands.stream().noneMatch(command -> command.contains("rm -rf")));
    }

    private static SandboxGitService service(
            GitlabWorkspaceManager manager,
            Sandbox sandbox) {
        GitlabTokenProvider tokenProvider = mock(GitlabTokenProvider.class);
        when(tokenProvider.access("test-env")).thenReturn(new GitlabAccess(
                "https://git.example.com/api/v4",
                TOKEN,
                GitlabAccess.AuthScheme.PRIVATE_TOKEN,
                false));
        SandboxProperties properties = new SandboxProperties();
        properties.setWorkspaceRoot("/workspace");
        return new SandboxGitService(manager, tokenProvider, properties);
    }

    private static RuntimeContext context(Sandbox sandbox) {
        return RuntimeContext.builder()
                .put(SandboxAcquireResult.class, SandboxAcquireResult.userManaged(sandbox))
                .build();
    }

    private static Sandbox sandbox() {
        Sandbox sandbox = mock(Sandbox.class,
                withSettings().extraInterfaces(SandboxFileTransfer.class));
        when(((SandboxFileTransfer) sandbox).supportsFileTransfer(anyString()))
                .thenReturn(true);
        return sandbox;
    }

    private static GitlabWorkspaceManager.Project project() {
        return new GitlabWorkspaceManager.Project(
                1367, "mtn/lms", "master",
                "http://git.example.com/mtn/lms.git",
                "http://git.example.com/mtn/lms");
    }

    private static ExecResult ok(String stdout) {
        return new ExecResult(0, stdout, "", false);
    }
}

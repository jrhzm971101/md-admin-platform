package com.md.agentplatform.server.workspace;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.md.agentplatform.model.workspace.response.WorkspaceRuntimeViews;
import io.agentscope.harness.agent.IsolationScope;
import io.agentscope.harness.agent.sandbox.impl.docker.DockerSandboxState;
import io.agentscope.harness.agent.sandbox.json.HarnessSandboxJacksonModule;
import io.agentscope.harness.agent.sandbox.snapshot.RemoteSnapshotClient;
import io.agentscope.harness.agent.sandbox.snapshot.RemoteSnapshotSpec;
import org.apache.commons.compress.archivers.tar.TarArchiveEntry;
import org.apache.commons.compress.archivers.tar.TarArchiveOutputStream;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

class WorkspaceRuntimeServiceTest {

    @Test
    void listsAndReadsOnlyRuntimeFilesFromTosArchive() throws Exception {
        byte[] archive = archive(
                "./MEMORY.md", "# memory\nlatest fact",
                "./memory/session.md", "session detail",
                "./memory/topics/plan.md", "nested",
                "./AGENTS.md", "must not be visible");

        List<WorkspaceRuntimeViews.EntryRow> root = WorkspaceRuntimeService.listArchive(
                new ByteArrayInputStream(archive), "");
        assertThat(root).extracting(WorkspaceRuntimeViews.EntryRow::path)
                .containsExactly("memory", "MEMORY.md");
        assertThat(root).allMatch(WorkspaceRuntimeViews.EntryRow::readOnly);

        List<WorkspaceRuntimeViews.EntryRow> memory = WorkspaceRuntimeService.listArchive(
                new ByteArrayInputStream(archive), "memory");
        assertThat(memory).extracting(WorkspaceRuntimeViews.EntryRow::path)
                .containsExactly("memory/topics", "memory/session.md");

        WorkspaceRuntimeService.ArchiveFile file = WorkspaceRuntimeService.readArchiveFile(
                new ByteArrayInputStream(archive), "MEMORY.md");
        assertThat(file.content()).isEqualTo("# memory\nlatest fact");
        assertThat(file.truncated()).isFalse();
    }

    @Test
    void rejectsArchivePathTraversal() {
        assertThat(WorkspaceRuntimeService.archivePath("./memory/../../secret")).isNull();
        assertThat(WorkspaceRuntimeService.archivePath("../secret")).isNull();
        assertThat(WorkspaceRuntimeService.archivePath(".env")).isNull();
    }

    @Test
    void browsesConfiguredTosDirectoriesWhileHidingDotFilesAndUnlistedPaths() throws Exception {
        byte[] archive = archive(
                "./code/mintech/src/Main.java", "class Main {}",
                "./code/mintech/.git/config", "must stay hidden",
                "./outputs/report.md", "not configured",
                "./node_modules/pkg/index.js", "excluded from snapshot");
        List<String> visible = List.of("code/", "MEMORY.md");

        List<WorkspaceRuntimeViews.EntryRow> root = WorkspaceRuntimeService.listArchive(
                new ByteArrayInputStream(archive), "", visible);
        assertThat(root).extracting(WorkspaceRuntimeViews.EntryRow::path)
                .containsExactly("code");

        List<WorkspaceRuntimeViews.EntryRow> repository = WorkspaceRuntimeService.listArchive(
                new ByteArrayInputStream(archive), "code/mintech", visible);
        assertThat(repository).extracting(WorkspaceRuntimeViews.EntryRow::path)
                .containsExactly("code/mintech/src");

        List<WorkspaceRuntimeViews.EntryRow> source = WorkspaceRuntimeService.listArchive(
                new ByteArrayInputStream(archive), "code/mintech/src", visible);
        assertThat(source).extracting(WorkspaceRuntimeViews.EntryRow::path)
                .containsExactly("code/mintech/src/Main.java");

        WorkspaceRuntimeService.ArchiveFile file = WorkspaceRuntimeService.readArchiveFile(
                new ByteArrayInputStream(archive), "code/mintech/src/Main.java");
        assertThat(file.content()).isEqualTo("class Main {}");
    }

    @Test
    void parsesDirectoryAndFileVisibilityRulesFromConfiguration() {
        List<WorkspaceRuntimeService.VisibleRule> rules =
                WorkspaceRuntimeService.parseVisibleRules(
                        List.of("code/", "outputs/reports/", "MEMORY.md"));

        assertThat(rules).containsExactly(
                new WorkspaceRuntimeService.VisibleRule("code", true),
                new WorkspaceRuntimeService.VisibleRule("outputs/reports", true),
                new WorkspaceRuntimeService.VisibleRule("MEMORY.md", false));
        org.assertj.core.api.Assertions.assertThatThrownBy(
                        () -> WorkspaceRuntimeService.parseVisibleRules(List.of("../secret/")))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void readsSnapshotPointerFromFrameworkSandboxState() throws Exception {
        ObjectMapper mapper = new ObjectMapper();
        mapper.findAndRegisterModules();
        mapper.registerModule(new HarnessSandboxJacksonModule());
        DockerSandboxState state = new DockerSandboxState();
        state.setSessionId("sandbox-session");
        state.setSnapshot(new RemoteSnapshotSpec(new NoopRemoteClient()).build("tos-snapshot-42"));

        String json = mapper.writeValueAsString(state);

        assertThat(WorkspaceRuntimeService.snapshotIdFromState(mapper, json))
                .isEqualTo("tos-snapshot-42");
    }

    @Test
    void resolvesMemoryRootByIsolationScope(@TempDir Path tempDir) {
        Path agentRoot = tempDir.resolve("e2_teroubleshooting_agent");

        assertThat(WorkspaceRuntimeService.runtimeMemoryRoot(
                agentRoot, IsolationScope.SESSION, "admin", "console-1"))
                .isEqualTo(agentRoot.resolve("console-1").toAbsolutePath().normalize());
        assertThat(WorkspaceRuntimeService.runtimeMemoryRoot(
                agentRoot, IsolationScope.USER, "admin", "console-1"))
                .isEqualTo(agentRoot.resolve("admin").toAbsolutePath().normalize());
        assertThat(WorkspaceRuntimeService.runtimeMemoryRoot(
                agentRoot, IsolationScope.AGENT, "admin", "console-1"))
                .isEqualTo(agentRoot.toAbsolutePath().normalize());
    }

    @Test
    void listsAndReadsMemoryOnlyFromHostWorkspace(@TempDir Path tempDir) throws Exception {
        Path root = WorkspaceRuntimeService.runtimeMemoryRoot(
                tempDir.resolve("e2_teroubleshooting_agent"),
                IsolationScope.SESSION, "admin", "console-d1de56d2");
        Files.createDirectories(root.resolve("memory"));
        Files.writeString(root.resolve("MEMORY.md"), "# memory\nlatest fact", StandardCharsets.UTF_8);
        Files.writeString(root.resolve("memory/2026-12-16.md"), "daily ledger", StandardCharsets.UTF_8);
        Files.writeString(root.resolve("AGENTS.md"), "must not be visible", StandardCharsets.UTF_8);

        List<WorkspaceRuntimeViews.EntryRow> rootEntries =
                WorkspaceRuntimeService.listLocalRuntime(root, "");
        assertThat(rootEntries).extracting(WorkspaceRuntimeViews.EntryRow::path)
                .containsExactly("memory", "MEMORY.md");
        assertThat(rootEntries).allMatch(WorkspaceRuntimeViews.EntryRow::readOnly);

        List<WorkspaceRuntimeViews.EntryRow> memoryEntries =
                WorkspaceRuntimeService.listLocalRuntime(root, "memory");
        assertThat(memoryEntries).extracting(WorkspaceRuntimeViews.EntryRow::path)
                .containsExactly("memory/2026-12-16.md");

        WorkspaceRuntimeService.ArchiveFile file =
                WorkspaceRuntimeService.readLocalRuntimeFile(root, "MEMORY.md", 1024);
        assertThat(file.content()).isEqualTo("# memory\nlatest fact");
        assertThat(file.truncated()).isFalse();
    }

    @Test
    void localRuntimeRejectsMissingAndTraversalFiles(@TempDir Path tempDir) {
        Path root = tempDir.resolve("agent").resolve("console-1");
        org.assertj.core.api.Assertions.assertThatThrownBy(
                        () -> WorkspaceRuntimeService.readLocalRuntimeFile(root, "MEMORY.md", 1024))
                .isInstanceOf(WorkspaceAdminException.class);
        org.assertj.core.api.Assertions.assertThatThrownBy(
                        () -> WorkspaceRuntimeService.readLocalRuntimeFile(root, "../secret", 1024))
                .isInstanceOf(RuntimeException.class);
    }

    private static byte[] archive(String... namesAndBodies) throws Exception {
        try (ByteArrayOutputStream output = new ByteArrayOutputStream();
             TarArchiveOutputStream tar = new TarArchiveOutputStream(output)) {
            for (int i = 0; i < namesAndBodies.length; i += 2) {
                byte[] body = namesAndBodies[i + 1].getBytes(StandardCharsets.UTF_8);
                TarArchiveEntry entry = new TarArchiveEntry(namesAndBodies[i]);
                entry.setSize(body.length);
                tar.putArchiveEntry(entry);
                tar.write(body);
                tar.closeArchiveEntry();
            }
            tar.finish();
            return output.toByteArray();
        }
    }

    private static final class NoopRemoteClient implements RemoteSnapshotClient {
        @Override
        public void upload(String snapshotId, InputStream data) {
        }

        @Override
        public InputStream download(String snapshotId) {
            return InputStream.nullInputStream();
        }

        @Override
        public boolean exists(String snapshotId) {
            return true;
        }
    }
}

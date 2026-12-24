package com.md.agentplatform.server.sandbox;

import com.volcengine.tos.TOSV2;
import org.apache.commons.compress.archivers.tar.TarArchiveEntry;
import org.apache.commons.compress.archivers.tar.TarArchiveInputStream;
import org.apache.commons.compress.archivers.tar.TarArchiveOutputStream;
import org.junit.jupiter.api.Test;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;

class TosRemoteSnapshotClientTest {

    private final TosRemoteSnapshotClient client =
            new TosRemoteSnapshotClient(mock(TOSV2.class), "bucket", "/snapshots/");

    @Test
    void objectKeyIsSafe() {
        assertThat(client.objectKey("normal-id"))
                .isEqualTo("snapshots/normal-id.tar");
        assertThat(client.objectKey("../tenant/session"))
                .matches("snapshots/[0-9a-f]{64}\\.tar");
    }

    @Test
    void normalizationRemovesWorkspaceRootEntry() throws Exception {
        byte[] source;
        try (ByteArrayOutputStream output = new ByteArrayOutputStream();
             TarArchiveOutputStream tar = new TarArchiveOutputStream(output)) {
            TarArchiveEntry root = new TarArchiveEntry("./");
            root.setMode(02755);
            tar.putArchiveEntry(root);
            tar.closeArchiveEntry();

            byte[] content = "marker-v1".getBytes(StandardCharsets.UTF_8);
            TarArchiveEntry marker = new TarArchiveEntry("./e2e-marker.txt");
            marker.setSize(content.length);
            tar.putArchiveEntry(marker);
            tar.write(content);
            tar.closeArchiveEntry();

            byte[] agents = "agent-config".getBytes(StandardCharsets.UTF_8);
            TarArchiveEntry config = new TarArchiveEntry("./AGENTS.md");
            config.setSize(agents.length);
            tar.putArchiveEntry(config);
            tar.write(agents);
            tar.closeArchiveEntry();
            tar.finish();
            source = output.toByteArray();
        }

        ByteArrayOutputStream normalized = new ByteArrayOutputStream();
        TosRemoteSnapshotClient.normalizeSnapshotArchive(
                new ByteArrayInputStream(source), normalized);

        List<String> names = new ArrayList<>();
        try (TarArchiveInputStream tar = new TarArchiveInputStream(
                new ByteArrayInputStream(normalized.toByteArray()))) {
            TarArchiveEntry entry;
            while ((entry = tar.getNextTarEntry()) != null) {
                names.add(entry.getName());
                if (entry.getName().endsWith("e2e-marker.txt")) {
                    assertThat(tar.readAllBytes())
                            .isEqualTo("marker-v1".getBytes(StandardCharsets.UTF_8));
                }
            }
        }
        assertThat(names).containsExactly("./e2e-marker.txt");
    }

    @Test
    void managedConfigIsExcludedFromSessionSnapshot() {
        assertThat(TosRemoteSnapshotClient.isManagedConfigEntry("./AGENTS.md")).isTrue();
        assertThat(TosRemoteSnapshotClient.isManagedConfigEntry("/subagents/planner.md")).isTrue();
        assertThat(TosRemoteSnapshotClient.isManagedConfigEntry("knowledge/faq.md")).isTrue();
        assertThat(TosRemoteSnapshotClient.isManagedConfigEntry("./MEMORY.md")).isFalse();
        assertThat(TosRemoteSnapshotClient.isManagedConfigEntry("./tasks/session.json")).isFalse();
    }

    @Test
    void configuredPathsAreExcludedButRuntimeMemoryRemains() throws Exception {
        byte[] source = archive(
                "./code/app/pom.xml", "<project/>",
                "./target/classes/a.class", "binary",
                "./memory/2026-12-09.md", "runtime memory",
                "./MEMORY.md", "summary",
                "./AGENTS.md", "managed config");

        ByteArrayOutputStream normalized = new ByteArrayOutputStream();
        TosRemoteSnapshotClient.normalizeSnapshotArchive(
                new ByteArrayInputStream(source),
                normalized,
                List.of("code/", "target/"));

        List<String> names = new ArrayList<>();
        try (TarArchiveInputStream tar = new TarArchiveInputStream(
                new ByteArrayInputStream(normalized.toByteArray()))) {
            TarArchiveEntry entry;
            while ((entry = tar.getNextTarEntry()) != null) {
                names.add(entry.getName());
            }
        }

        assertThat(names).containsExactlyInAnyOrder(
                "./memory/2026-12-09.md",
                "./MEMORY.md");
    }

    @Test
    void configuredGlobPatternsAreSupported() {
        assertThat(TosRemoteSnapshotClient.matchesExcludePath(
                "./code/app/target/classes/A.class", List.of("code/**/target/**"))).isTrue();
        assertThat(TosRemoteSnapshotClient.matchesExcludePath(
                "./memory/2026-12-09.md", List.of("code/**/target/**"))).isFalse();
        assertThat(TosRemoteSnapshotClient.matchesExcludePath(
                "./code/lms/lms-core/target/classes/A.class", List.of("target/"))).isTrue();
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
}

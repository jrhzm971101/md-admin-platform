package com.md.agentplatform.server.tool.git;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Base64;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class GitlabPushPlanTest {

    @TempDir
    Path tempDir;

    @Test
    void comparesFileTreesAndBuildsGitLabCommitActions() throws Exception {
        Path base = Files.createDirectories(tempDir.resolve("base"));
        Path local = Files.createDirectories(tempDir.resolve("local"));

        write(base, "modify.txt", "old\n");
        write(base, "delete.txt", "remove me\n");
        write(base, "unchanged.txt", "same\n");
        write(base, GitlabWorkspaceManager.MANIFEST_FILE, "agent metadata");
        writeBytes(base, "binary.bin", new byte[]{0, 1, 2});

        write(local, "modify.txt", "new\n");
        write(local, "add.txt", "hello 世界\n");
        write(local, "unchanged.txt", "same\n");
        writeBytes(local, "binary.bin", new byte[]{0, 9, 2});
        write(local, GitlabWorkspaceManager.MANIFEST_FILE, "new agent metadata");
        write(local, ".git/config", "[core]\n");
        write(local, "dir/.md-agent-workspace.json", "project file\n");

        List<GitlabPushPlan.Change> changes = GitlabPushPlan.diff(base, local);

        assertEquals(List.of(
                        "delete delete.txt",
                        "create add.txt",
                        "update binary.bin",
                        "create dir/.md-agent-workspace.json",
                        "update modify.txt"),
                changes.stream().map(change -> change.action() + " " + change.path()).toList());

        ObjectNode payload = GitlabPushPlan.payload("feature/push", "feat: add files", changes);
        assertEquals("feature/push", payload.path("branch").asText());
        assertEquals("feat: add files", payload.path("commit_message").asText());

        JsonNode actions = payload.path("actions");
        assertEquals(changes.size(), actions.size());
        JsonNode delete = actions.get(0);
        assertEquals("delete", delete.path("action").asText());
        assertEquals("delete.txt", delete.path("file_path").asText());
        assertTrue(delete.path("content").isMissingNode());

        JsonNode text = action(actions, "modify.txt");
        assertEquals("update", text.path("action").asText());
        assertEquals("new\n", text.path("content").asText());
        assertTrue(text.path("encoding").isMissingNode());

        JsonNode binary = action(actions, "binary.bin");
        assertEquals("base64", binary.path("encoding").asText());
        assertEquals("AAkC", binary.path("content").asText());
        assertEquals(3, Base64.getDecoder().decode(binary.path("content").asText()).length);
    }

    @Test
    void identicalTreesProduceNoActions() throws Exception {
        Path base = Files.createDirectories(tempDir.resolve("base"));
        Path local = Files.createDirectories(tempDir.resolve("local"));
        write(base, "same.txt", "same\n");
        write(local, "same.txt", "same\n");
        write(local, GitlabWorkspaceManager.MANIFEST_FILE, "metadata only");

        assertTrue(GitlabPushPlan.diff(base, local).isEmpty());
    }

    private static JsonNode action(JsonNode actions, String path) {
        for (JsonNode action : actions) {
            if (path.equals(action.path("file_path").asText())) {
                return action;
            }
        }
        throw new AssertionError("missing action for " + path);
    }

    private static void write(Path root, String relative, String content) throws Exception {
        Path file = root.resolve(relative);
        Files.createDirectories(file.getParent());
        Files.writeString(file, content, StandardCharsets.UTF_8);
    }

    private static void writeBytes(Path root, String relative, byte[] content) throws Exception {
        Path file = root.resolve(relative);
        Files.createDirectories(file.getParent());
        Files.write(file, content);
    }
}

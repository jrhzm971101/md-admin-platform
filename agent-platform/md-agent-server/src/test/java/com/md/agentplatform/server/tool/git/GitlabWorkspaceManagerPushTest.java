package com.md.agentplatform.server.tool.git;

import com.fasterxml.jackson.databind.JsonNode;
import com.md.agentplatform.server.config.GitlabProperties;
import com.md.agentplatform.server.util.JsonUtil;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.test.web.client.MockRestServiceServer;
import org.springframework.web.client.RestTemplate;

import java.io.ByteArrayOutputStream;
import java.lang.reflect.Field;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.concurrent.atomic.AtomicReference;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.client.ExpectedCount.once;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.content;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.header;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.method;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.requestTo;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withStatus;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withSuccess;

class GitlabWorkspaceManagerPushTest {

    private static final String API = "https://git.example.com/api/v4";
    private static final String OLD_SHA = "1111111111111111111111111111111111111111";
    private static final String NEW_SHA = "2222222222222222222222222222222222222222";

    @TempDir
    Path tempDir;

    @Test
    void pushesLocalDiffAsOneCommitAndAdvancesWorkspaceManifest() throws Exception {
        Path workspace = workspace();
        write(workspace, "modify.txt", "new\n");
        write(workspace, "add.txt", "added\n");
        write(workspace, "unchanged.txt", "same\n");
        byte[] archive = archive(
                "modify.txt", "old\n",
                "delete.txt", "removed\n",
                "unchanged.txt", "same\n");

        Fixture fixture = fixture(archive);
        AtomicReference<JsonNode> requestBody = new AtomicReference<>();
        fixture.api()
                .expect(once(), requestTo(API + "/projects/1367"))
                .andExpect(method(HttpMethod.GET))
                .andRespond(withStatus(HttpStatus.OK)
                        .contentType(MediaType.APPLICATION_JSON)
                        .body(projectJson()));
        fixture.api()
                .expect(once(), requestTo(API + "/projects/1367/repository/branches/master"))
                .andExpect(method(HttpMethod.GET))
                .andRespond(withStatus(HttpStatus.OK)
                        .contentType(MediaType.APPLICATION_JSON)
                        .body("""
                                {"name":"master","commit":{"id":"%s"}}
                                """.formatted(OLD_SHA)));
        fixture.archive()
                .expect(once(), requestTo(API + "/projects/1367/repository/archive.zip?sha=" + OLD_SHA))
                .andExpect(method(HttpMethod.GET))
                .andRespond(withSuccess(archive, MediaType.APPLICATION_OCTET_STREAM));
        fixture.api()
                .expect(once(), requestTo(API + "/projects/1367/repository/commits"))
                .andExpect(method(HttpMethod.POST))
                .andExpect(header("PRIVATE-TOKEN", "test-token"))
                .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_JSON))
                .andExpect(request -> requestBody.set(
                        JsonUtil.parse(new String(
                                ((ByteArrayOutputStream) request.getBody()).toByteArray(),
                                StandardCharsets.UTF_8))))
                .andRespond(withStatus(HttpStatus.CREATED)
                        .contentType(MediaType.APPLICATION_JSON)
                        .body("""
                                {"id":"%s","committed_date":"2026-12-24T08:00:00Z"}
                                """.formatted(NEW_SHA)));

        GitlabWorkspaceManager.PushResult result =
                fixture.manager().push("test-env", workspace.toString(), "master", "feat: push from snapshot");

        assertTrue(result.pushed());
        assertEquals(OLD_SHA, result.previousCommitSha());
        assertEquals(NEW_SHA, result.commitSha());
        assertEquals("master", result.branch());
        assertEquals(3, result.changes().size());
        assertEquals(NEW_SHA, fixture.manager().readManifest(workspace).commitSha());

        JsonNode payload = requestBody.get();
        assertEquals("master", payload.path("branch").asText());
        assertEquals("feat: push from snapshot", payload.path("commit_message").asText());
        JsonNode actions = payload.path("actions");
        assertEquals(3, actions.size());
        assertEquals("delete", actions.get(0).path("action").asText());
        assertEquals("delete.txt", actions.get(0).path("file_path").asText());
        assertEquals("create", actions.get(1).path("action").asText());
        assertEquals("add.txt", actions.get(1).path("file_path").asText());
        assertEquals("update", actions.get(2).path("action").asText());
        assertEquals("modify.txt", actions.get(2).path("file_path").asText());
        assertEquals("new\n", actions.get(2).path("content").asText());

        fixture.api().verify();
        fixture.archive().verify();
    }

    @Test
    void rejectsPushWhenRemoteBranchHasMoved() throws Exception {
        Path workspace = workspace();
        write(workspace, "modify.txt", "local edit\n");

        Fixture fixture = fixture(new byte[0]);
        fixture.api()
                .expect(once(), requestTo(API + "/projects/1367"))
                .andExpect(method(HttpMethod.GET))
                .andRespond(withStatus(HttpStatus.OK)
                        .contentType(MediaType.APPLICATION_JSON)
                        .body(projectJson()));
        fixture.api()
                .expect(once(), requestTo(API + "/projects/1367/repository/branches/master"))
                .andExpect(method(HttpMethod.GET))
                .andRespond(withStatus(HttpStatus.OK)
                        .contentType(MediaType.APPLICATION_JSON)
                        .body("""
                                {"name":"master","commit":{"id":"%s"}}
                                """.formatted(NEW_SHA)));

        IllegalStateException error = assertThrows(IllegalStateException.class,
                () -> fixture.manager().push("test-env", workspace.toString(), null, "should fail"));

        assertTrue(error.getMessage().contains("请先用 git-pull"), error.getMessage());
        assertEquals(OLD_SHA, fixture.manager().readManifest(workspace).commitSha());
        fixture.api().verify();
        fixture.archive().verify();
    }

    private Path workspace() throws Exception {
        Path workspace = tempDir.resolve("lms/master");
        Files.createDirectories(workspace);
        Files.writeString(workspace.resolve(GitlabWorkspaceManager.MANIFEST_FILE), """
                {
                  "version": "3",
                  "environment": "test-env",
                  "projectId": 1367,
                  "projectPath": "mtn/lms",
                  "alias": "lms",
                  "branch": "master",
                  "commitSha": "%s",
                  "commitDate": "2026-12-23T08:00:00Z",
                  "refType": "branch",
                  "kind": "base",
                  "fetchedAt": "2026-12-23T08:01:00Z"
                }
                """.formatted(OLD_SHA), StandardCharsets.UTF_8);
        return workspace;
    }

    private Fixture fixture(byte[] archive) throws Exception {
        GitlabProperties properties = new GitlabProperties();
        properties.setBaseDir(tempDir.toString());

        GitlabTokenProvider tokenProvider = mock(GitlabTokenProvider.class);
        when(tokenProvider.access("test-env")).thenReturn(new GitlabAccess(
                API, "test-token", GitlabAccess.AuthScheme.PRIVATE_TOKEN, false));

        RestTemplate apiTemplate = new RestTemplate();
        RestTemplate archiveTemplate = new RestTemplate();
        MockRestServiceServer api = MockRestServiceServer.bindTo(apiTemplate).build();
        MockRestServiceServer archiveServer = MockRestServiceServer.bindTo(archiveTemplate).build();

        GitlabWorkspaceManager manager = new GitlabWorkspaceManager();
        setField(manager, "gitlabProperties", properties);
        setField(manager, "gitlabTokenProvider", tokenProvider);
        setField(manager, "apiTemplate", apiTemplate);
        setField(manager, "archiveTemplate", archiveTemplate);
        return new Fixture(manager, api, archiveServer);
    }

    private static String projectJson() {
        return """
                {
                  "id": 1367,
                  "path_with_namespace": "mtn/lms",
                  "default_branch": "master",
                  "http_url_to_repo": "https://git.example.com/mtn/lms.git",
                  "web_url": "https://git.example.com/mtn/lms"
                }
                """;
    }

    private static byte[] archive(String... pathAndContents) throws Exception {
        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        try (ZipOutputStream zip = new ZipOutputStream(bytes, StandardCharsets.UTF_8)) {
            for (int i = 0; i < pathAndContents.length; i += 2) {
                zip.putNextEntry(new ZipEntry("lms-master-abc/" + pathAndContents[i]));
                zip.write(pathAndContents[i + 1].getBytes(StandardCharsets.UTF_8));
                zip.closeEntry();
            }
        }
        return bytes.toByteArray();
    }

    private static void write(Path root, String relative, String content) throws Exception {
        Path file = root.resolve(relative);
        Files.createDirectories(file.getParent());
        Files.writeString(file, content, StandardCharsets.UTF_8);
    }

    private static void setField(Object target, String name, Object value) throws Exception {
        Field field = target.getClass().getDeclaredField(name);
        field.setAccessible(true);
        field.set(target, value);
    }

    private record Fixture(GitlabWorkspaceManager manager,
                           MockRestServiceServer api,
                           MockRestServiceServer archive) {
    }
}

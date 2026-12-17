package com.md.agentplatform.server.workspace;

import com.md.agentplatform.model.agent.entity.AgentWorkspaceEntity;
import com.md.agentplatform.model.workspace.response.WorkspaceConfigCatalogRow;
import com.md.agentplatform.model.workspace.response.WorkspaceConfigFileRow;
import com.md.agentplatform.model.workspace.response.WorkspaceConfigVersionRow;
import com.md.agentplatform.model.workspace.response.WorkspaceConfigViews;
import com.md.agentplatform.server.config.AgentPlatformProperties;
import com.md.agentplatform.server.config.PlatformRuntimeProperties;
import com.md.agentplatform.server.config.SandboxProperties;
import com.md.agentplatform.server.controlplane.store.mapper.AgentWorkspaceMapper;
import io.agentscope.harness.agent.sandbox.ExecResult;
import io.agentscope.harness.agent.sandbox.Sandbox;
import io.agentscope.harness.agent.sandbox.SandboxFileTransfer;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.Mock;
import org.springframework.beans.factory.ObjectProvider;

import java.nio.charset.StandardCharsets;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.mockito.Mockito.withSettings;
import static org.mockito.MockitoAnnotations.openMocks;

class WorkspaceConfigServiceTest {

    @Mock
    private WorkspaceConfigMapper mapper;
    @Mock
    private AgentWorkspaceMapper agentWorkspaceMapper;
    @Mock
    private WorkspaceObjectStore objectStore;
    @Mock
    private ObjectProvider<WorkspaceObjectStore> objectStoreProvider;
    private WorkspaceConfigService service;
    private SandboxProperties sandboxProperties;

    @BeforeEach
    void setUp() {
        openMocks(this);
        AgentWorkspaceEntity agent = new AgentWorkspaceEntity();
        agent.setAgentName("writer");
        when(agentWorkspaceMapper.selectById("writer")).thenReturn(agent);
        WorkspaceConfigCatalogRow catalog = new WorkspaceConfigCatalogRow();
        catalog.setRevision(4L);
        when(mapper.selectCatalogForUpdate("writer", "AGENT", "writer")).thenReturn(catalog);
        when(objectStoreProvider.getIfAvailable()).thenReturn(objectStore);
        when(objectStore.put(any(), any(), any(), any()))
                .thenReturn(new WorkspaceObjectStore.StoredObject("etag-1", "version-1"));
        when(mapper.insertFile(any(), any(), anyLong())).thenReturn(1);
        when(mapper.updateFile(any(), anyLong(), any(), anyLong())).thenReturn(1);
        when(mapper.insertVersion(any())).thenReturn(1);

        sandboxProperties = new SandboxProperties();
        service = new WorkspaceConfigService(
                mapper,
                agentWorkspaceMapper,
                new WorkspacePathGuard(),
                new AgentPlatformProperties(),
                sandboxProperties,
                new PlatformRuntimeProperties(),
                objectStoreProvider);
    }

    @Test
    void createWritesImmutableObjectAndMetadata() {
        WorkspaceConfigViews.SaveResult result = service.save(
                "writer", "AGENT", "writer", "AGENTS.md",
                "# Agent\n", null, "alice", "initial");

        assertThat(result.revision()).isEqualTo(5);
        assertThat(result.version()).isEqualTo(1);
        assertThat(result.sha256()).hasSize(64);
        assertThat(result.effectiveAt()).isEqualTo(WorkspaceConfigService.EFFECTIVE_AT_NEXT_CALL);
        verify(objectStore).put(
                eq("md-agent-platform/workspace-config/v1/agents/writer/scopes/agent/writer/revisions/5/"
                        + "QUdFTlRTLm1k"),
                eq("# Agent\n".getBytes(StandardCharsets.UTF_8)),
                eq("text/markdown; charset=utf-8"),
                any());
        verify(mapper).insertFile(any(), eq("alice"), anyLong());
        verify(mapper).insertVersion(any());
    }

    @Test
    void agentRowsExposeSandboxOrLocalStorageMode() {
        AgentWorkspaceEntity agent = new AgentWorkspaceEntity();
        agent.setAgentName("writer");
        when(agentWorkspaceMapper.selectList(any())).thenReturn(List.of(agent));
        when(mapper.listCatalogs()).thenReturn(List.of());

        sandboxProperties.setEnabled(true);
        assertThat(service.listAgents())
                .singleElement()
                .extracting(WorkspaceConfigViews.AgentRow::storageMode)
                .isEqualTo("TOS");

        sandboxProperties.setEnabled(false);
        assertThat(service.listAgents())
                .singleElement()
                .extracting(WorkspaceConfigViews.AgentRow::storageMode)
                .isEqualTo("LOCAL");
    }

    @Test
    void rootListingIncludesAgentOwnedSkillsDirectory() {
        when(mapper.listFiles("writer", "AGENT", "writer")).thenReturn(List.of());

        WorkspaceConfigViews.DirectoryView view =
                service.list("writer", "AGENT", "writer", "");

        assertThat(view.entries())
                .extracting(WorkspaceConfigViews.EntryRow::name)
                .contains("knowledge", "subagents", "skills");
    }

    @Test
    void syncFromSandboxUploadsSelfEvolvedSkillsToTos() throws Exception {
        Sandbox sandbox = mock(Sandbox.class,
                withSettings().extraInterfaces(SandboxFileTransfer.class));
        SandboxFileTransfer transfer = (SandboxFileTransfer) sandbox;
        when(sandbox.exec(any(), any(), any())).thenReturn(new ExecResult(
                0,
                "/workspace/skills/cmr-sync/SKILL.md\n"
                        + "/workspace/skills/cmr-sync/references/run.md\n",
                "",
                false));
        byte[] skill = "---\nname: cmr-sync\n---\nbody\n".getBytes(StandardCharsets.UTF_8);
        byte[] reference = "# run\n".getBytes(StandardCharsets.UTF_8);
        when(transfer.downloadFile("/workspace/skills/cmr-sync/SKILL.md")).thenReturn(skill);
        when(transfer.downloadFile("/workspace/skills/cmr-sync/references/run.md"))
                .thenReturn(reference);
        when(mapper.listFiles("writer", "AGENT", "writer")).thenReturn(List.of());

        int changed = service.syncFromSandbox("writer", sandbox);

        assertThat(changed).isEqualTo(2);
        verify(mapper, times(2)).insertFile(any(), eq("agent:writer"), anyLong());
        verify(objectStore, times(2)).put(any(), any(), any(), any());
        verify(mapper, times(2)).insertVersion(any());
    }

    @Test
    void syncFromSandboxSkipsFileWithSameContent() throws Exception {
        byte[] skill = "same-skill".getBytes(StandardCharsets.UTF_8);
        WorkspaceConfigFileRow existing = file("skills/cmr-sync/SKILL.md", 1);
        existing.setSha256(sha256(skill));
        when(mapper.listFiles("writer", "AGENT", "writer")).thenReturn(List.of(existing));
        Sandbox sandbox = mock(Sandbox.class,
                withSettings().extraInterfaces(SandboxFileTransfer.class));
        when(sandbox.exec(any(), any(), any())).thenReturn(
                new ExecResult(0, "/workspace/skills/cmr-sync/SKILL.md\n", "", false));
        when(((SandboxFileTransfer) sandbox).downloadFile("/workspace/skills/cmr-sync/SKILL.md"))
                .thenReturn(skill);

        int changed = service.syncFromSandbox("writer", sandbox);

        assertThat(changed).isZero();
        verify(objectStore, never()).put(any(), any(), any(), any());
    }

    @Test
    void syncFromSandboxTombstonesActiveSkillAfterArchiveMove() throws Exception {
        WorkspaceConfigFileRow logical = file("skills/cmr-sync/SKILL.md", 1);
        WorkspaceConfigCatalogRow catalog = new WorkspaceConfigCatalogRow();
        catalog.setRevision(7L);
        when(mapper.selectCatalogForUpdate("writer", "AGENT", "writer")).thenReturn(catalog);
        when(mapper.listFiles("writer", "AGENT", "writer")).thenReturn(List.of(logical));
        when(mapper.tombstoneFile(eq("writer"), eq("AGENT"), eq("writer"),
                eq("skills/cmr-sync/SKILL.md"), anyLong(), eq("agent:writer"), anyLong()))
                .thenReturn(1);
        Sandbox sandbox = mock(Sandbox.class,
                withSettings().extraInterfaces(SandboxFileTransfer.class));
        when(sandbox.exec(any(), any(), any())).thenReturn(new ExecResult(
                0, "/workspace/skills/.archive/cmr-sync-20261217081500/SKILL.md\n", "", false));
        when(((SandboxFileTransfer) sandbox).downloadFile(
                "/workspace/skills/.archive/cmr-sync-20261217081500/SKILL.md"))
                .thenReturn("archived".getBytes(StandardCharsets.UTF_8));

        int changed = service.syncFromSandbox("writer", sandbox);

        assertThat(changed).isGreaterThanOrEqualTo(2);
        verify(mapper).tombstoneFile(eq("writer"), eq("AGENT"), eq("writer"),
                eq("skills/cmr-sync/SKILL.md"), anyLong(), eq("agent:writer"), anyLong());
    }

    @Test
    void syncFromSandboxPersistsKnowledgeRenameAndTombstonesOldFile() throws Exception {
        WorkspaceConfigFileRow old = file("knowledge/cmr-environment-service-description.md", 1);
        WorkspaceConfigCatalogRow catalog = new WorkspaceConfigCatalogRow();
        catalog.setRevision(9L);
        when(mapper.findCatalog("writer", "AGENT", "writer")).thenReturn(catalog);
        when(mapper.selectCatalogForUpdate("writer", "AGENT", "writer")).thenReturn(catalog);
        when(mapper.listFiles("writer", "AGENT", "writer")).thenReturn(List.of(old));
        when(mapper.tombstoneFile(eq("writer"), eq("AGENT"), eq("writer"),
                eq("knowledge/cmr-environment-service-description.md"), anyLong(),
                eq("agent:writer"), anyLong())).thenReturn(1);
        Sandbox sandbox = mock(Sandbox.class,
                withSettings().extraInterfaces(SandboxFileTransfer.class));
        when(sandbox.exec(any(), any(), any())).thenReturn(new ExecResult(
                0,
                "__MD_SYNC_MARKER__a9:u0\n"
                        + "/workspace/knowledge/log-query-service-domain-knowledge.md\n",
                "",
                false));
        byte[] content = "# 日志查询服务相关的领域知识\n".getBytes(StandardCharsets.UTF_8);
        when(((SandboxFileTransfer) sandbox).downloadFile(
                "/workspace/knowledge/log-query-service-domain-knowledge.md"))
                .thenReturn(content);

        int changed = service.syncFromSandbox("writer", sandbox);

        assertThat(changed).isGreaterThanOrEqualTo(2);
        verify(mapper).insertFile(any(), eq("agent:writer"), anyLong());
        verify(mapper).tombstoneFile(eq("writer"), eq("AGENT"), eq("writer"),
                eq("knowledge/cmr-environment-service-description.md"), anyLong(),
                eq("agent:writer"), anyLong());
    }

    @Test
    void syncFromSandboxSkipsDeletesWhenTosRevisionChangedDuringRun() throws Exception {
        WorkspaceConfigFileRow old = file("knowledge/edited-on-page.md", 1);
        WorkspaceConfigCatalogRow catalog = new WorkspaceConfigCatalogRow();
        catalog.setRevision(9L);
        when(mapper.findCatalog("writer", "AGENT", "writer")).thenReturn(catalog);
        when(mapper.selectCatalogForUpdate("writer", "AGENT", "writer")).thenReturn(catalog);
        when(mapper.listFiles("writer", "AGENT", "writer")).thenReturn(List.of(old));
        Sandbox sandbox = mock(Sandbox.class,
                withSettings().extraInterfaces(SandboxFileTransfer.class));
        when(sandbox.exec(any(), any(), any())).thenReturn(new ExecResult(
                0,
                "__MD_SYNC_MARKER__a7:u0\n/workspace/knowledge/new-from-agent.md\n",
                "",
                false));
        when(((SandboxFileTransfer) sandbox).downloadFile("/workspace/knowledge/new-from-agent.md"))
                .thenReturn("# new\n".getBytes(StandardCharsets.UTF_8));

        int changed = service.syncFromSandbox("writer", sandbox);

        assertThat(changed).isEqualTo(1);
        verify(mapper).insertFile(any(), eq("agent:writer"), anyLong());
        verify(mapper, never()).tombstoneFile(eq("writer"), eq("AGENT"), eq("writer"),
                eq("knowledge/edited-on-page.md"), anyLong(), eq("agent:writer"), anyLong());
    }

    @Test
    void updateRequiresExpectedVersion() {
        WorkspaceConfigFileRow current = new WorkspaceConfigFileRow();
        current.setEntityVersion(2L);
        current.setDeleted(false);
        when(mapper.findFile("writer", "AGENT", "writer", "AGENTS.md")).thenReturn(current);

        assertThatThrownBy(() -> service.save(
                "writer", "AGENT", "writer", "AGENTS.md", "# New\n", null, "alice", null))
                .isInstanceOf(WorkspaceConfigException.class)
                .extracting("kind")
                .isEqualTo(WorkspaceConfigException.Kind.CONFLICT);
    }

    @Test
    void deleteTombstonesDirectoryContents() {
        WorkspaceConfigFileRow first = file("knowledge/a.md", 1);
        WorkspaceConfigFileRow second = file("knowledge/sub/b.md", 1);
        when(mapper.listFiles("writer", "AGENT", "writer"))
                .thenReturn(List.of(first, second));
        when(mapper.tombstoneFile(eq("writer"), eq("AGENT"), eq("writer"), any(), eq(5L),
                eq("alice"), anyLong())).thenReturn(1);

        WorkspaceConfigViews.DeleteResult result =
                service.delete("writer", "AGENT", "writer", "knowledge", "alice");

        assertThat(result.deletedFiles()).isEqualTo(2);
        verify(mapper).tombstoneFile(
                eq("writer"), eq("AGENT"), eq("writer"), eq("knowledge/a.md"),
                eq(5L), eq("alice"), anyLong());
        verify(mapper).tombstoneFile(
                eq("writer"), eq("AGENT"), eq("writer"), eq("knowledge/sub/b.md"),
                eq(5L), eq("alice"), anyLong());
    }

    @Test
    void syncUploadsConfigAndRevisionMarker() throws Exception {
        WorkspaceConfigCatalogRow agentCatalog = new WorkspaceConfigCatalogRow();
        agentCatalog.setRevision(7L);
        when(mapper.findCatalog("writer", "AGENT", "writer")).thenReturn(agentCatalog);
        WorkspaceConfigFileRow file = file("AGENTS.md", 3);
        file.setObjectKey("obj/agents");
        when(mapper.listFiles("writer", "AGENT", "writer")).thenReturn(List.of(file));
        when(objectStore.get("obj/agents")).thenReturn("# Agent\n".getBytes(StandardCharsets.UTF_8));

        Sandbox sandbox = mock(Sandbox.class,
                withSettings().extraInterfaces(SandboxFileTransfer.class));
        when(sandbox.exec(any(), any(), any())).thenReturn(
                new ExecResult(0, "", "", false));

        String marker = service.syncToSandbox("writer", null, sandbox);

        assertThat(marker).isEqualTo("a7:u0");
        verify((SandboxFileTransfer) sandbox).uploadFile(
                "/workspace/AGENTS.md", "# Agent\n".getBytes(StandardCharsets.UTF_8));
        verify(sandbox).exec(any(), eq(
                "mkdir -p '/workspace' && printf %s 'a7:u0' > '/workspace/.workspace-config-revision'"), eq(10));
    }

    @Test
    void userTombstoneRemovesSandboxCopyWhenNoAgentFallbackExists() throws Exception {
        WorkspaceConfigCatalogRow userCatalog = new WorkspaceConfigCatalogRow();
        userCatalog.setRevision(7L);
        when(mapper.findCatalog("writer", "USER", "alice")).thenReturn(userCatalog);
        WorkspaceConfigFileRow deleted = file("knowledge/private.md", 2);
        deleted.setScopeType("USER");
        deleted.setScopeId("alice");
        deleted.setDeleted(true);
        when(mapper.listFiles("writer", "USER", "alice")).thenReturn(List.of(deleted));

        Sandbox sandbox = mock(Sandbox.class,
                withSettings().extraInterfaces(SandboxFileTransfer.class));
        when(sandbox.exec(any(), any(), any())).thenReturn(new ExecResult(0, "", "", false));

        service.syncToSandbox("writer", "alice", sandbox);

        verify(sandbox).exec(any(),
                eq("rm -f -- '/workspace/knowledge/private.md'"), eq(10));
    }

    @Test
    void syncFailsWhenSandboxDeleteCommandFails() throws Exception {
        WorkspaceConfigCatalogRow agentCatalog = new WorkspaceConfigCatalogRow();
        agentCatalog.setRevision(7L);
        when(mapper.findCatalog("writer", "AGENT", "writer")).thenReturn(agentCatalog);
        WorkspaceConfigFileRow deleted = file("AGENTS.md", 3);
        deleted.setDeleted(true);
        when(mapper.listFiles("writer", "AGENT", "writer")).thenReturn(List.of(deleted));

        Sandbox sandbox = mock(Sandbox.class,
                withSettings().extraInterfaces(SandboxFileTransfer.class));
        when(sandbox.exec(any(), any(), any())).thenReturn(
                new ExecResult(1, "", "cat: missing marker", false),
                new ExecResult(1, "", "rm: permission denied", false));

        assertThatThrownBy(() -> service.syncToSandbox("writer", null, sandbox))
                .isInstanceOf(WorkspaceConfigException.class)
                .extracting("kind")
                .isEqualTo(WorkspaceConfigException.Kind.UNAVAILABLE);
    }

    @Test
    void syncFailsWhenRevisionMarkerCannotBeWritten() throws Exception {
        WorkspaceConfigCatalogRow agentCatalog = new WorkspaceConfigCatalogRow();
        agentCatalog.setRevision(7L);
        when(mapper.findCatalog("writer", "AGENT", "writer")).thenReturn(agentCatalog);
        WorkspaceConfigFileRow file = file("AGENTS.md", 3);
        file.setObjectKey("obj/agents");
        when(mapper.listFiles("writer", "AGENT", "writer")).thenReturn(List.of(file));
        when(objectStore.get("obj/agents")).thenReturn("# Agent\n".getBytes(StandardCharsets.UTF_8));

        Sandbox sandbox = mock(Sandbox.class,
                withSettings().extraInterfaces(SandboxFileTransfer.class));
        when(sandbox.exec(any(), any(), any())).thenReturn(
                new ExecResult(1, "", "cat: missing marker", false),
                new ExecResult(1, "", "printf: read-only file system", false));

        assertThatThrownBy(() -> service.syncToSandbox("writer", null, sandbox))
                .isInstanceOf(WorkspaceConfigException.class)
                .extracting("kind")
                .isEqualTo(WorkspaceConfigException.Kind.UNAVAILABLE);
    }

    private static WorkspaceConfigFileRow file(String path, long version) {
        WorkspaceConfigFileRow row = new WorkspaceConfigFileRow();
        row.setAgentName("writer");
        row.setScopeType("AGENT");
        row.setScopeId("writer");
        row.setLogicalPath(path);
        row.setEntityVersion(version);
        row.setRevision(4L);
        row.setDeleted(false);
        row.setSizeBytes(10L);
        return row;
    }

    private static String sha256(byte[] bytes) {
        try {
            return java.util.HexFormat.of().formatHex(
                    java.security.MessageDigest.getInstance("SHA-256").digest(bytes));
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }
}

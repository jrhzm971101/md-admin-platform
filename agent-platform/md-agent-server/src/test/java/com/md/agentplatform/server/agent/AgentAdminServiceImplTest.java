package com.md.agentplatform.server.agent;

import com.md.agentplatform.model.agent.response.AgentRowView;
import com.md.agentplatform.model.agent.response.AgentOptionView;

import com.md.agentplatform.server.controlplane.ControlPlanePublishService;
import com.md.agentplatform.server.controlplane.ControlPlaneValidator;
import com.md.agentplatform.model.agent.model.AgentDefinitionBundle;
import com.md.agentplatform.server.controlplane.store.ControlPlaneStore;
import com.md.agentplatform.server.controlplane.store.ResourceType;
import com.md.agentplatform.model.agent.entity.AgentEntity;
import com.md.agentplatform.server.dataaccess.DataRoleAccessService;
import com.md.agentplatform.model.dataaccess.model.DataRoleResourceType;
import org.junit.jupiter.api.Test;
import org.springframework.security.oauth2.jwt.Jwt;

import java.util.List;
import java.util.Map;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class AgentAdminServiceImplTest {

    @Test
    void listFiltersRowsByDataRoleScope() {
        ControlPlaneStore store = mock(ControlPlaneStore.class);
        DataRoleAccessService authorization = mock(DataRoleAccessService.class);
        AgentManager agentManager = mock(AgentManager.class);
        Jwt jwt = mock(Jwt.class);
        AgentDefinitionBundle visible = bundle("visible");
        AgentDefinitionBundle hidden = bundle("hidden");
        when(store.loadAllAgentBundles()).thenReturn(List.of(visible, hidden));
        when(authorization.snapshot(jwt)).thenReturn(
                new DataRoleAccessService.AccessSnapshot(false, "1", "alice", Set.of()));
        when(authorization.canAccess(
                org.mockito.ArgumentMatchers.any(DataRoleAccessService.AccessSnapshot.class),
                eq(DataRoleResourceType.AGENT),
                eq("visible"),
                isNull())).thenReturn(true);
        when(authorization.canAccess(
                org.mockito.ArgumentMatchers.any(DataRoleAccessService.AccessSnapshot.class),
                eq(DataRoleResourceType.AGENT),
                eq("hidden"),
                isNull())).thenReturn(false);
        when(agentManager.exists("visible")).thenReturn(true);

        AgentAdminServiceImpl service = service(store, authorization, agentManager);

        List<AgentRowView> rows = service.list(jwt).block();

        assertEquals(List.of("visible"), rows.stream().map(AgentRowView::agentName).toList());
        assertTrue(rows.get(0).loaded());
    }

    @Test
    void optionsReturnOnlyAccessibleRuntimeAgentsWithoutLoadingBundles() {
        ControlPlaneStore store = mock(ControlPlaneStore.class);
        DataRoleAccessService authorization = mock(DataRoleAccessService.class);
        AgentManager agentManager = mock(AgentManager.class);
        Jwt jwt = mock(Jwt.class);
        AgentEntity visible = agent("visible");
        AgentEntity hidden = agent("hidden");
        when(store.listAgents()).thenReturn(List.of(visible, hidden));
        when(authorization.snapshot(jwt)).thenReturn(
                new DataRoleAccessService.AccessSnapshot(false, "1", "alice", Set.of()));
        when(authorization.canAccess(
                org.mockito.ArgumentMatchers.any(DataRoleAccessService.AccessSnapshot.class),
                eq(DataRoleResourceType.AGENT),
                eq("visible"),
                isNull())).thenReturn(true);
        when(authorization.canAccess(
                org.mockito.ArgumentMatchers.any(DataRoleAccessService.AccessSnapshot.class),
                eq(DataRoleResourceType.AGENT),
                eq("hidden"),
                isNull())).thenReturn(false);
        when(agentManager.exists("visible")).thenReturn(true);

        List<AgentOptionView> options = service(store, authorization, agentManager)
                .listOptions(jwt)
                .block();

        assertEquals(1, options.size());
        assertEquals("visible", options.get(0).agentName());
        assertEquals("visible display", options.get(0).displayName());
        assertTrue(options.get(0).loaded());
    }

    @Test
    void detailTranslatesMissingAgentToBusinessNotFound() {
        ControlPlaneStore store = mock(ControlPlaneStore.class);
        when(store.loadAgentBundle("missing")).thenReturn(null);
        AgentAdminServiceImpl service = service(
                store, mock(DataRoleAccessService.class), mock(AgentManager.class));

        AgentAdminException error = assertThrows(
                AgentAdminException.class,
                () -> service.detail("missing").block());

        assertEquals(AgentAdminException.Kind.NOT_FOUND, error.kind());
    }

    @Test
    void deleteRejectsAgentReferencedByParentAgents() {
        ControlPlaneStore store = mock(ControlPlaneStore.class);
        AgentManager agentManager = mock(AgentManager.class);
        when(store.findAgent("child")).thenReturn(new AgentEntity());
        when(store.findReferencingAgents(ResourceType.AGENT, "child"))
                .thenReturn(List.of("parent-a", "parent-b"));
        AgentAdminServiceImpl service = service(
                store, mock(DataRoleAccessService.class), agentManager);

        AgentAdminException error = assertThrows(
                AgentAdminException.class,
                () -> service.delete("child").block());

        assertEquals(AgentAdminException.Kind.CONFLICT, error.kind());
        assertEquals(List.of("parent-a", "parent-b"), error.details().get("referencingAgents"));
    }

    @Test
    void createRejectsDuplicateAgentName() {
        ControlPlaneStore store = mock(ControlPlaneStore.class);
        ControlPlaneValidator validator = mock(ControlPlaneValidator.class);
        when(store.createAgent(org.mockito.ArgumentMatchers.any(), eq("admin"))).thenReturn(false);
        AgentAdminServiceImpl service = new AgentAdminServiceImpl(
                store,
                validator,
                mock(ControlPlanePublishService.class),
                mock(AgentManager.class),
                mock(DataRoleAccessService.class));

        AgentAdminException error = assertThrows(
                AgentAdminException.class,
                () -> service.create(bundle("duplicate"), "admin").block());

        assertEquals(AgentAdminException.Kind.CONFLICT, error.kind());
    }

    private static AgentAdminServiceImpl service(
            ControlPlaneStore store,
            DataRoleAccessService authorization,
            AgentManager agentManager) {
        return new AgentAdminServiceImpl(
                store,
                mock(ControlPlaneValidator.class),
                mock(ControlPlanePublishService.class),
                agentManager,
                authorization);
    }

    private static AgentDefinitionBundle bundle(String name) {
        AgentEntity agent = agent(name);
        AgentDefinitionBundle bundle = new AgentDefinitionBundle();
        bundle.setAgent(agent);
        bundle.setToolGroupKeys(List.of());
        bundle.setSubAgents(List.of());
        return bundle;
    }

    private static AgentEntity agent(String name) {
        AgentEntity agent = new AgentEntity();
        agent.setAgentName(name);
        agent.setDisplayName(name + " display");
        agent.setAgentType("REACT");
        return agent;
    }
}

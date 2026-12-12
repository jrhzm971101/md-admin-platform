package com.md.agentplatform.server.agent;

import com.md.agentplatform.model.agent.entity.AgentEntity;
import com.md.agentplatform.model.agent.model.AgentDefinitionBundle;
import com.md.agentplatform.model.agent.response.AgentOptionView;
import com.md.agentplatform.model.agent.response.AgentRowView;
import com.md.agentplatform.model.common.response.PageResult;
import com.md.agentplatform.server.controlplane.ControlPlanePublishService;
import com.md.agentplatform.server.controlplane.ControlPlaneReadModel;
import com.md.agentplatform.server.controlplane.ControlPlaneValidator;
import com.md.agentplatform.server.controlplane.store.ControlPlaneStore;
import com.md.agentplatform.server.controlplane.store.ResourceType;
import org.junit.jupiter.api.Test;
import org.springframework.security.oauth2.jwt.Jwt;

import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class AgentAdminServiceImplTest {

    @Test
    void listUsesReadModelAndReportsRuntimeLoadedState() {
        ControlPlaneStore store = mock(ControlPlaneStore.class);
        ControlPlaneReadModel readModel = mock(ControlPlaneReadModel.class);
        AgentManager agentManager = mock(AgentManager.class);
        when(readModel.agentBundles()).thenReturn(List.of(bundle("visible"), bundle("hidden")));
        when(agentManager.exists("visible")).thenReturn(true);

        List<AgentRowView> rows = service(store, readModel, agentManager).list(mock(Jwt.class)).block();

        assertEquals(List.of("visible", "hidden"), rows.stream().map(AgentRowView::agentName).toList());
        assertTrue(rows.get(0).loaded());
        assertTrue(!rows.get(1).loaded());
    }

    @Test
    void listPageFiltersSortsAndPaginatesTheSharedSnapshot() {
        ControlPlaneStore store = mock(ControlPlaneStore.class);
        ControlPlaneReadModel readModel = mock(ControlPlaneReadModel.class);
        AgentManager agentManager = mock(AgentManager.class);
        AgentDefinitionBundle newer = bundle("newer", "REACT", 200L);
        AgentDefinitionBundle older = bundle("older", "REACT", 100L);
        AgentDefinitionBundle harness = bundle("harness", "HARNESS", 300L);
        when(readModel.agentBundles()).thenReturn(List.of(older, harness, newer));

        PageResult<AgentRowView> page = service(store, readModel, agentManager)
                .listPage(mock(Jwt.class), null, "REACT", null, null, 1, 1)
                .block();

        assertEquals(2, page.total());
        assertEquals(List.of("newer"), page.items().stream().map(AgentRowView::agentName).toList());
    }

    @Test
    void optionsUseTheLightweightAgentSnapshot() {
        ControlPlaneStore store = mock(ControlPlaneStore.class);
        ControlPlaneReadModel readModel = mock(ControlPlaneReadModel.class);
        AgentManager agentManager = mock(AgentManager.class);
        when(readModel.agents()).thenReturn(List.of(agent("visible")));
        when(agentManager.exists("visible")).thenReturn(true);

        List<AgentOptionView> options = service(store, readModel, agentManager)
                .listOptions(mock(Jwt.class))
                .block();

        assertEquals(1, options.size());
        assertEquals("visible", options.get(0).agentName());
        assertEquals("visible display", options.get(0).displayName());
        assertTrue(options.get(0).loaded());
    }

    @Test
    void detailTranslatesMissingAgentToBusinessNotFound() {
        ControlPlaneReadModel readModel = mock(ControlPlaneReadModel.class);
        when(readModel.agentBundle("missing")).thenReturn(null);
        AgentAdminServiceImpl service = service(
                mock(ControlPlaneStore.class), readModel, mock(AgentManager.class));

        AgentAdminException error = assertThrows(
                AgentAdminException.class,
                () -> service.detail("missing").block());

        assertEquals(AgentAdminException.Kind.NOT_FOUND, error.kind());
    }

    @Test
    void successfulCreateInvalidatesTheReadModel() {
        ControlPlaneStore store = mock(ControlPlaneStore.class);
        ControlPlaneReadModel readModel = mock(ControlPlaneReadModel.class);
        when(store.createAgent(any(), eq("admin"))).thenReturn(true);

        service(store, readModel, mock(AgentManager.class))
                .create(bundle("created"), "admin")
                .block();

        verify(readModel).invalidate();
    }

    @Test
    void deleteRejectsAgentReferencedByParentAgents() {
        ControlPlaneStore store = mock(ControlPlaneStore.class);
        when(store.findAgent("child")).thenReturn(new AgentEntity());
        when(store.findReferencingAgents(ResourceType.AGENT, "child"))
                .thenReturn(List.of("parent-a", "parent-b"));
        AgentAdminServiceImpl service = service(
                store, mock(ControlPlaneReadModel.class), mock(AgentManager.class));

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
        when(store.createAgent(any(), eq("admin"))).thenReturn(false);
        AgentAdminServiceImpl service = new AgentAdminServiceImpl(
                store,
                mock(ControlPlaneReadModel.class),
                validator,
                mock(ControlPlanePublishService.class),
                mock(AgentManager.class));

        AgentAdminException error = assertThrows(
                AgentAdminException.class,
                () -> service.create(bundle("duplicate"), "admin").block());

        assertEquals(AgentAdminException.Kind.CONFLICT, error.kind());
    }

    private static AgentAdminServiceImpl service(
            ControlPlaneStore store,
            ControlPlaneReadModel readModel,
            AgentManager agentManager) {
        return new AgentAdminServiceImpl(
                store,
                readModel,
                mock(ControlPlaneValidator.class),
                mock(ControlPlanePublishService.class),
                agentManager);
    }

    private static AgentDefinitionBundle bundle(String name) {
        return bundle(name, "REACT", 0L);
    }

    private static AgentDefinitionBundle bundle(String name, String type, long updatedAt) {
        AgentDefinitionBundle bundle = new AgentDefinitionBundle();
        bundle.setAgent(agent(name, type, updatedAt));
        bundle.setToolGroupKeys(List.of());
        bundle.setSubAgents(List.of());
        return bundle;
    }

    private static AgentEntity agent(String name) {
        return agent(name, "REACT", 0L);
    }

    private static AgentEntity agent(String name, String type, long updatedAt) {
        AgentEntity agent = new AgentEntity();
        agent.setAgentName(name);
        agent.setDisplayName(name + " display");
        agent.setAgentType(type);
        agent.setUpdatedAtMs(updatedAt);
        return agent;
    }
}

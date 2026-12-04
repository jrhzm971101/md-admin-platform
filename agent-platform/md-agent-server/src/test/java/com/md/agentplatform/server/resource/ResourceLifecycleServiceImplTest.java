package com.md.agentplatform.server.resource;

import com.md.agentplatform.server.controlplane.ControlPlanePublishService;
import com.md.agentplatform.server.controlplane.store.ControlPlaneStore;
import com.md.agentplatform.server.controlplane.store.ResourceType;
import com.md.agentplatform.server.controlplane.store.entity.PromptEntity;
import com.md.agentplatform.server.resource.impl.ResourceLifecycleServiceImpl;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.concurrent.atomic.AtomicBoolean;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class ResourceLifecycleServiceImplTest {

    @Test
    void deleteRejectsMissingResource() {
        ControlPlaneStore store = mock(ControlPlaneStore.class);
        when(store.findPrompt("missing")).thenReturn(null);
        ResourceLifecycleServiceImpl service = new ResourceLifecycleServiceImpl(
                store, mock(ControlPlanePublishService.class));

        ResourceAdminException error = assertThrows(
                ResourceAdminException.class,
                () -> service.delete(ResourceType.PROMPT, "missing", () -> {
                }));

        assertEquals(ResourceAdminException.Kind.NOT_FOUND, error.kind());
    }

    @Test
    void deleteRejectsReferencedResourceWithoutCallingDeleteAction() {
        ControlPlaneStore store = mock(ControlPlaneStore.class);
        when(store.findPrompt("shared")).thenReturn(new PromptEntity());
        when(store.findReferencingAgents(ResourceType.PROMPT, "shared"))
                .thenReturn(List.of("agent-a"));
        AtomicBoolean deleted = new AtomicBoolean();
        ResourceLifecycleServiceImpl service = new ResourceLifecycleServiceImpl(
                store, mock(ControlPlanePublishService.class));

        ResourceAdminException error = assertThrows(
                ResourceAdminException.class,
                () -> service.delete(ResourceType.PROMPT, "shared", () -> deleted.set(true)));

        assertEquals(ResourceAdminException.Kind.CONFLICT, error.kind());
        assertEquals(List.of("agent-a"), error.details().get("referencingAgents"));
        assertFalse(deleted.get());
    }

    @Test
    void publishRejectsMissingResourceBeforeCallingPublishService() {
        ControlPlaneStore store = mock(ControlPlaneStore.class);
        when(store.findSkillMeta("missing")).thenReturn(null);
        ControlPlanePublishService publishService = mock(ControlPlanePublishService.class);
        ResourceLifecycleServiceImpl service =
                new ResourceLifecycleServiceImpl(store, publishService);

        ResourceAdminException error = assertThrows(
                ResourceAdminException.class,
                () -> service.publish(ResourceType.SKILL, "missing", "admin", null));

        assertEquals(ResourceAdminException.Kind.NOT_FOUND, error.kind());
    }
}

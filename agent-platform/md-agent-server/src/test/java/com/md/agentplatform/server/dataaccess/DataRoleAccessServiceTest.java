package com.md.agentplatform.server.dataaccess;

import com.md.agentplatform.model.agent.model.AgentDefinition;
import com.md.agentplatform.model.dataaccess.entity.DataRoleResourceEntity;
import com.md.agentplatform.model.dataaccess.model.DataRoleResourceType;

import com.md.agentplatform.server.agent.AgentDefinitionResolver;
import com.md.agentplatform.server.agent.ToolCatalog;
import com.md.agentplatform.server.controlplane.store.ControlPlaneStore;
import com.md.agentplatform.server.controlplane.store.mapper.DataRoleResourceMapper;
import com.md.agentplatform.server.controlplane.store.mapper.ToolGroupMapper;
import com.md.agentplatform.server.schedule.store.ScheduleMapper;
import org.junit.jupiter.api.Test;
import org.springframework.security.oauth2.jwt.Jwt;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class DataRoleAccessServiceTest {

    @Test
    void resourceOwnershipUsesPreferredUsernameWhileRoleBindingUsesSubject() {
        DataRoleResourceMapper resourceMapper = mock(DataRoleResourceMapper.class);
        when(resourceMapper.findGrantedToUser(5L)).thenReturn(List.of());
        DataRoleAccessService service = new DataRoleAccessService(
                true,
                resourceMapper,
                mock(ControlPlaneStore.class),
                mock(ToolGroupMapper.class),
                mock(ScheduleMapper.class),
                mock(ToolCatalog.class),
                mock(AgentDefinitionResolver.class));
        Jwt jwt = Jwt.withTokenValue("token")
                .header("alg", "none")
                .subject("5")
                .claim("preferred_username", "alice")
                .claim("role", "VIEWER")
                .build();

        DataRoleAccessService.AccessSnapshot snapshot = service.snapshot(jwt);

        assertTrue(service.canAccess(
                snapshot, DataRoleResourceType.AGENT, "owned-agent", "alice"));
        assertFalse(service.canAccess(
                snapshot, DataRoleResourceType.AGENT, "legacy-sub-owner", "5"));
        assertEquals("alice", service.actor(jwt, "console"),
                "业务归属必须使用 preferred_username，而不是数字 subject 或客户端默认值");
        assertEquals("alice", service.actor("alice", "console"));
        assertEquals("5", service.userId(jwt, null),
                "数据角色绑定仍使用数字 subject");

        service.snapshot(jwt);
        verify(resourceMapper, times(1)).findGrantedToUser(5L);

        service.invalidateAccessCache();
        service.snapshot(jwt);
        verify(resourceMapper, times(2)).findGrantedToUser(5L);
    }

    @Test
    void agentInvocationRequiresUsePermissionForTheWholeResourceChain() {
        DataRoleResourceMapper resourceMapper = mock(DataRoleResourceMapper.class);
        when(resourceMapper.findGrantedToUser(5L)).thenReturn(List.of(
                grant("AGENT", "support-agent"),
                grant("PROMPT", "support-prompt")));
        AgentDefinitionResolver definitions = mock(AgentDefinitionResolver.class);
        when(definitions.resolve("support-agent")).thenReturn(agentDefinition("support-agent"));
        DataRoleAccessService service = service(resourceMapper, definitions);

        ResourceAuthorizationException error = assertThrows(
                ResourceAuthorizationException.class,
                () -> service.requireAgentInvocation(
                        userJwt("5", "liuwei", "AGENT_USER"), "support-agent"));

        assertEquals("RESOURCE_ACCESS_DENIED", error.code());
        assertTrue(error.getMessage().contains("MODEL/support-model"));
    }

    @Test
    void globalAdminCanUseAgentWithoutExplicitDataRoleGrants() {
        DataRoleResourceMapper resourceMapper = mock(DataRoleResourceMapper.class);
        AgentDefinitionResolver definitions = mock(AgentDefinitionResolver.class);
        when(definitions.resolve("support-agent")).thenReturn(agentDefinition("support-agent"));

        service(resourceMapper, definitions).requireAgentInvocation(
                userJwt("9", "admin", "ADMIN"), "support-agent");
    }

    @Test
    void agentPlatformManagerCanUseAgentWithoutExplicitDataRoleGrants() {
        DataRoleResourceMapper resourceMapper = mock(DataRoleResourceMapper.class);
        AgentDefinitionResolver definitions = mock(AgentDefinitionResolver.class);
        when(definitions.resolve("support-agent")).thenReturn(agentDefinition("support-agent"));
        Jwt jwt = Jwt.withTokenValue("token")
                .header("alg", "none")
                .subject("9")
                .claim("preferred_username", "manager")
                .claim("role", "USER")
                .claim("platform_permissions", java.util.Map.of(
                        "agent", List.of("agent:use", "agent:manage")))
                .build();

        service(resourceMapper, definitions).requireAgentInvocation(
                jwt, "support-agent");
    }

    private static DataRoleAccessService service(
            DataRoleResourceMapper resourceMapper,
            AgentDefinitionResolver definitions) {
        return new DataRoleAccessService(
                true,
                resourceMapper,
                mock(ControlPlaneStore.class),
                mock(ToolGroupMapper.class),
                mock(ScheduleMapper.class),
                mock(ToolCatalog.class),
                definitions);
    }

    private static DataRoleResourceEntity grant(String type, String key) {
        DataRoleResourceEntity entity = new DataRoleResourceEntity();
        entity.setResourceType(type);
        entity.setResourceKey(key);
        return entity;
    }

    private static AgentDefinition agentDefinition(String name) {
        AgentDefinition definition = new AgentDefinition();
        definition.setName(name);
        definition.setPromptKey("support-prompt");
        definition.setModelRef("support-model");
        return definition;
    }

    private static Jwt userJwt(String subject, String username, String role) {
        return Jwt.withTokenValue("token")
                .header("alg", "none")
                .subject(subject)
                .claim("preferred_username", username)
                .claim("role", role)
                .claim("platform_permissions", java.util.Map.of(
                        "agent", List.of("agent:use")))
                .build();
    }
}

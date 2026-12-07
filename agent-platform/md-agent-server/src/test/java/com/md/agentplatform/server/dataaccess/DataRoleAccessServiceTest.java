package com.md.agentplatform.server.dataaccess;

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
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;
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
    }
}

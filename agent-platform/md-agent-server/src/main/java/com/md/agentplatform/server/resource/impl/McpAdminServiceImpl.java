package com.md.agentplatform.server.resource.impl;

import com.md.agentplatform.server.controlplane.ControlPlanePublishService.PublishResult;
import com.md.agentplatform.server.controlplane.store.ControlPlaneStore;
import com.md.agentplatform.server.controlplane.store.ResourceType;
import com.md.agentplatform.server.controlplane.store.ResourceVersionInfo;
import com.md.agentplatform.server.controlplane.store.entity.McpServerEntity;
import com.md.agentplatform.server.dataaccess.DataRoleAccessService;
import com.md.agentplatform.server.dataaccess.DataRoleResourceType;
import com.md.agentplatform.server.resource.McpAdminService;
import com.md.agentplatform.server.resource.ResourceAdminException;
import com.md.agentplatform.server.resource.ResourceLifecycleService;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.stereotype.Service;
import reactor.core.publisher.Mono;

import java.util.List;

/** MCP 服务连接配置管理用例实现。 */
@Service
public class McpAdminServiceImpl implements McpAdminService {

    private final ControlPlaneStore store;
    private final DataRoleAccessService authorization;
    private final ResourceLifecycleService lifecycle;

    public McpAdminServiceImpl(
            ControlPlaneStore store,
            DataRoleAccessService authorization,
            ResourceLifecycleService lifecycle) {
        this.store = store;
        this.authorization = authorization;
        this.lifecycle = lifecycle;
    }

    @Override
    public Mono<List<McpServerEntity>> list(Jwt jwt) {
        return ResourceExecution.blocking(() -> {
            DataRoleAccessService.AccessSnapshot access = authorization.snapshot(jwt);
            return store.listMcpServers().stream()
                    .filter(server -> authorization.canAccess(
                            access,
                            DataRoleResourceType.MCP,
                            server.getServerName(),
                            server.getCreatedBy()))
                    .toList();
        });
    }

    @Override
    public Mono<McpServerEntity> get(String name) {
        return ResourceExecution.blocking(() -> {
            McpServerEntity server = store.findMcpServer(name);
            if (server == null) {
                throw ResourceAdminException.notFound("mcp", name);
            }
            return server;
        });
    }

    @Override
    public Mono<McpServerEntity> create(McpServerEntity body, String operator) {
        return ResourceExecution.blocking(() -> {
            if (!store.createMcpServer(body, operator(operator))) {
                throw ResourceAdminException.conflict("MCP 已存在: " + body.getServerName());
            }
            return body;
        });
    }

    @Override
    public Mono<McpServerEntity> save(String name, McpServerEntity body, String operator) {
        return ResourceExecution.blocking(() -> {
            body.setServerName(name);
            if (!store.saveMcpServer(body, operator(operator))) {
                throw ResourceAdminException.notFound("mcp", name);
            }
            return body;
        });
    }

    @Override
    public Mono<Void> delete(String name) {
        return ResourceExecution.blocking(() -> {
            lifecycle.delete(ResourceType.MCP, name, () -> store.deleteMcpServer(name));
            return null;
        });
    }

    @Override
    public Mono<PublishResult> publish(String name, String operator, String changeNote) {
        return ResourceExecution.blocking(
                () -> lifecycle.publish(ResourceType.MCP, name, operator, changeNote));
    }

    @Override
    public Mono<List<ResourceVersionInfo>> versions(String name) {
        return ResourceExecution.blocking(() -> lifecycle.versions(ResourceType.MCP, name));
    }

    @Override
    public Mono<PublishResult> rollback(String name, int version, String operator) {
        return ResourceExecution.blocking(
                () -> lifecycle.rollback(ResourceType.MCP, name, version, operator));
    }

    private static String operator(String raw) {
        return raw == null || raw.isBlank() ? "console" : raw.trim();
    }
}

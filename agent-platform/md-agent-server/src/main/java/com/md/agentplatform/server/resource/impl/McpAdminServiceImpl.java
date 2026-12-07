package com.md.agentplatform.server.resource.impl;

import com.md.agentplatform.server.controlplane.ControlPlanePublishService.PublishResult;
import com.md.agentplatform.server.controlplane.store.ControlPlaneStore;
import com.md.agentplatform.server.controlplane.store.ResourceType;
import com.md.agentplatform.model.resource.response.ResourceVersionInfo;
import com.md.agentplatform.model.resource.entity.McpServerEntity;
import com.md.agentplatform.model.common.response.PageResult;
import com.md.agentplatform.server.dataaccess.DataRoleAccessService;
import com.md.agentplatform.model.dataaccess.model.DataRoleResourceType;
import com.md.agentplatform.server.resource.McpAdminService;
import com.md.agentplatform.server.resource.ResourceAdminException;
import com.md.agentplatform.server.resource.ResourceLifecycleService;
import com.md.agentplatform.server.common.PageQuery;
import com.md.agentplatform.server.controlplane.store.mapper.McpServerMapper;
import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.stereotype.Service;
import reactor.core.publisher.Mono;

import java.util.List;
import java.util.Set;

/** MCP 服务连接配置管理用例实现。 */
@Service
public class McpAdminServiceImpl implements McpAdminService {

    private final ControlPlaneStore store;
    private final DataRoleAccessService authorization;
    private final ResourceLifecycleService lifecycle;
    private final McpServerMapper mcpServerMapper;

    public McpAdminServiceImpl(
            ControlPlaneStore store,
            DataRoleAccessService authorization,
            ResourceLifecycleService lifecycle,
            McpServerMapper mcpServerMapper) {
        this.store = store;
        this.authorization = authorization;
        this.lifecycle = lifecycle;
        this.mcpServerMapper = mcpServerMapper;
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
    public Mono<PageResult<McpServerEntity>> listPage(
            Jwt jwt, String keyword, Boolean enabled, String transport,
            String mountedAgent, int page, int size) {
        return ResourceExecution.blocking(() -> {
            PageQuery pageQuery = PageQuery.of(page, size);
            DataRoleAccessService.AccessSnapshot access = authorization.snapshot(jwt);
            var query = Wrappers.<McpServerEntity>lambdaQuery()
                    .and(keyword != null && !keyword.isBlank(), wrapper -> wrapper
                            .like(McpServerEntity::getServerName, keyword.trim())
                            .or().like(McpServerEntity::getDisplayName, keyword.trim())
                            .or().like(McpServerEntity::getDescription, keyword.trim()))
                    .eq(enabled != null, McpServerEntity::getEnabled, enabled)
                    .eq(transport != null && !transport.isBlank(),
                            McpServerEntity::getTransport,
                            transport == null ? null : transport.trim())
                    .apply(mountedAgent != null && !mountedAgent.isBlank(),
                            "EXISTS (SELECT 1 FROM md_agent_ref ar "
                                    + "WHERE JSON_CONTAINS(ar.mcp_names, "
                                    + "JSON_QUOTE(md_mcp_server.server_name)) AND ar.agent_name = {0})",
                            mountedAgent == null ? null : mountedAgent.trim());
            applyAccess(query, access);
            long total = mcpServerMapper.selectCount(query);
            List<McpServerEntity> rows = mcpServerMapper.selectList(query
                    .orderByDesc(McpServerEntity::getUpdatedAtMs)
                    .orderByAsc(McpServerEntity::getServerName)
                    .last("LIMIT " + pageQuery.size() + " OFFSET " + pageQuery.offset()));
            return PageResult.of(rows, total, pageQuery.page(), pageQuery.size());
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

    private void applyAccess(
            com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper<McpServerEntity> query,
            DataRoleAccessService.AccessSnapshot access) {
        if (access.superAdmin()) {
            return;
        }
        Set<String> granted = authorization.grantedKeys(access, DataRoleResourceType.MCP);
        String username = authorization.username(access);
        if ((username == null || username.isBlank()) && (granted == null || granted.isEmpty())) {
            query.apply("1 = 0");
            return;
        }
        query.and(wrapper -> {
            if (username != null && !username.isBlank()) {
                wrapper.eq(McpServerEntity::getCreatedBy, username);
            }
            if (granted != null && !granted.isEmpty()) {
                if (username != null && !username.isBlank()) {
                    wrapper.or();
                }
                wrapper.in(McpServerEntity::getServerName, granted);
            }
        });
    }
}

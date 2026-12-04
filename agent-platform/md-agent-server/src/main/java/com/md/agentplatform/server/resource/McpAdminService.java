package com.md.agentplatform.server.resource;

import com.md.agentplatform.server.controlplane.ControlPlanePublishService.PublishResult;
import com.md.agentplatform.server.controlplane.store.ResourceVersionInfo;
import com.md.agentplatform.server.controlplane.store.entity.McpServerEntity;
import org.springframework.security.oauth2.jwt.Jwt;
import reactor.core.publisher.Mono;

import java.util.List;

/** MCP 服务连接配置管理用例。 */
public interface McpAdminService {

    Mono<List<McpServerEntity>> list(Jwt jwt);

    Mono<McpServerEntity> get(String name);

    Mono<McpServerEntity> create(McpServerEntity body, String operator);

    Mono<McpServerEntity> save(String name, McpServerEntity body, String operator);

    Mono<Void> delete(String name);

    Mono<PublishResult> publish(String name, String operator, String changeNote);

    Mono<List<ResourceVersionInfo>> versions(String name);

    Mono<PublishResult> rollback(String name, int version, String operator);
}

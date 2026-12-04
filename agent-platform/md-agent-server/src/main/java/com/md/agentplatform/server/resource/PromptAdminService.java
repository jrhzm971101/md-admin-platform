package com.md.agentplatform.server.resource;

import com.md.agentplatform.server.controlplane.ControlPlanePublishService.PublishResult;
import com.md.agentplatform.server.controlplane.store.ResourceVersionInfo;
import com.md.agentplatform.server.controlplane.store.entity.PromptEntity;
import org.springframework.security.oauth2.jwt.Jwt;
import reactor.core.publisher.Mono;

import java.util.List;

/** Prompt 管理用例。 */
public interface PromptAdminService {

    Mono<List<PromptEntity>> list(Jwt jwt);

    Mono<PromptEntity> get(String key);

    Mono<PromptEntity> create(PromptEntity body, String operator);

    Mono<PromptEntity> save(String key, PromptEntity body, String operator);

    Mono<Void> delete(String key);

    Mono<PublishResult> publish(String key, String operator, String changeNote);

    Mono<List<ResourceVersionInfo>> versions(String key);

    Mono<PublishResult> rollback(String key, int version, String operator);
}

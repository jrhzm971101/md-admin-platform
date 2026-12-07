package com.md.agentplatform.server.resource;

import com.md.agentplatform.server.controlplane.ControlPlanePublishService.PublishResult;
import com.md.agentplatform.model.resource.response.ResourceVersionInfo;
import com.md.agentplatform.model.resource.entity.PromptEntity;
import com.md.agentplatform.model.common.response.PageResult;
import org.springframework.security.oauth2.jwt.Jwt;
import reactor.core.publisher.Mono;

import java.util.List;

/** Prompt 管理用例。 */
public interface PromptAdminService {

    Mono<List<PromptEntity>> list(Jwt jwt);

    Mono<PageResult<PromptEntity>> listPage(
            Jwt jwt, String keyword, String status, String ownerAgent, int page, int size);

    Mono<PromptEntity> get(String key);

    Mono<PromptEntity> create(PromptEntity body, String operator);

    Mono<PromptEntity> save(String key, PromptEntity body, String operator);

    Mono<Void> delete(String key);

    Mono<PublishResult> publish(String key, String operator, String changeNote);

    Mono<List<ResourceVersionInfo>> versions(String key);

    Mono<PublishResult> rollback(String key, int version, String operator);
}

package com.md.agentplatform.server.resource.impl;

import com.md.agentplatform.server.controlplane.ControlPlanePublishService.PublishResult;
import com.md.agentplatform.server.controlplane.store.ControlPlaneStore;
import com.md.agentplatform.server.controlplane.store.ResourceType;
import com.md.agentplatform.server.controlplane.store.ResourceVersionInfo;
import com.md.agentplatform.server.controlplane.store.entity.PromptEntity;
import com.md.agentplatform.server.dataaccess.DataRoleAccessService;
import com.md.agentplatform.server.dataaccess.DataRoleResourceType;
import com.md.agentplatform.server.resource.PromptAdminService;
import com.md.agentplatform.server.resource.ResourceAdminException;
import com.md.agentplatform.server.resource.ResourceLifecycleService;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.stereotype.Service;
import reactor.core.publisher.Mono;

import java.util.List;

/** Prompt 管理用例实现。 */
@Service
public class PromptAdminServiceImpl implements PromptAdminService {

    private final ControlPlaneStore store;
    private final DataRoleAccessService authorization;
    private final ResourceLifecycleService lifecycle;

    public PromptAdminServiceImpl(
            ControlPlaneStore store,
            DataRoleAccessService authorization,
            ResourceLifecycleService lifecycle) {
        this.store = store;
        this.authorization = authorization;
        this.lifecycle = lifecycle;
    }

    @Override
    public Mono<List<PromptEntity>> list(Jwt jwt) {
        return ResourceExecution.blocking(() -> {
            DataRoleAccessService.AccessSnapshot access = authorization.snapshot(jwt);
            return store.listPrompts().stream()
                    .filter(prompt -> authorization.canAccess(
                            access,
                            DataRoleResourceType.PROMPT,
                            prompt.getPromptKey(),
                            prompt.getCreatedBy()))
                    .toList();
        });
    }

    @Override
    public Mono<PromptEntity> get(String key) {
        return ResourceExecution.blocking(() -> {
            PromptEntity prompt = store.findPrompt(key);
            if (prompt == null) {
                throw ResourceAdminException.notFound("prompt", key);
            }
            return prompt;
        });
    }

    @Override
    public Mono<PromptEntity> create(PromptEntity body, String operator) {
        return ResourceExecution.blocking(() -> {
            if (!store.createPrompt(body, operator(operator))) {
                throw ResourceAdminException.conflict("prompt-key 已存在: " + body.getPromptKey());
            }
            return body;
        });
    }

    @Override
    public Mono<PromptEntity> save(String key, PromptEntity body, String operator) {
        return ResourceExecution.blocking(() -> {
            body.setPromptKey(key);
            if (!store.savePrompt(body, operator(operator))) {
                throw ResourceAdminException.notFound("prompt", key);
            }
            return body;
        });
    }

    @Override
    public Mono<Void> delete(String key) {
        return ResourceExecution.blocking(() -> {
            lifecycle.delete(ResourceType.PROMPT, key, () -> store.deletePrompt(key));
            return null;
        });
    }

    @Override
    public Mono<PublishResult> publish(String key, String operator, String changeNote) {
        return ResourceExecution.blocking(
                () -> lifecycle.publish(ResourceType.PROMPT, key, operator, changeNote));
    }

    @Override
    public Mono<List<ResourceVersionInfo>> versions(String key) {
        return ResourceExecution.blocking(() -> lifecycle.versions(ResourceType.PROMPT, key));
    }

    @Override
    public Mono<PublishResult> rollback(String key, int version, String operator) {
        return ResourceExecution.blocking(
                () -> lifecycle.rollback(ResourceType.PROMPT, key, version, operator));
    }

    private static String operator(String raw) {
        return raw == null || raw.isBlank() ? "console" : raw.trim();
    }
}

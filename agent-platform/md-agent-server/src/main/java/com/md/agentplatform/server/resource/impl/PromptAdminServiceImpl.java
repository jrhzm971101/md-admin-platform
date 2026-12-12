package com.md.agentplatform.server.resource.impl;

import com.md.agentplatform.server.controlplane.ControlPlanePublishService.PublishResult;
import com.md.agentplatform.server.controlplane.ControlPlaneReadModel;
import com.md.agentplatform.server.controlplane.store.ControlPlaneStore;
import com.md.agentplatform.server.controlplane.store.ResourceType;
import com.md.agentplatform.model.resource.response.ResourceVersionInfo;
import com.md.agentplatform.model.resource.entity.PromptEntity;
import com.md.agentplatform.model.common.response.PageResult;
import com.md.agentplatform.server.resource.PromptAdminService;
import com.md.agentplatform.server.resource.ResourceAdminException;
import com.md.agentplatform.server.resource.ResourceLifecycleService;
import com.md.agentplatform.server.common.PageQuery;
import com.md.agentplatform.server.controlplane.store.mapper.PromptMapper;
import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.stereotype.Service;
import reactor.core.publisher.Mono;

import java.util.List;

/** Prompt 管理用例实现。 */
@Service
public class PromptAdminServiceImpl implements PromptAdminService {

    private final ControlPlaneStore store;
    private final ControlPlaneReadModel readModel;
    private final ResourceLifecycleService lifecycle;
    private final PromptMapper promptMapper;

    public PromptAdminServiceImpl(
            ControlPlaneStore store,
            ControlPlaneReadModel readModel,
            ResourceLifecycleService lifecycle,
            PromptMapper promptMapper) {
        this.store = store;
        this.readModel = readModel;
        this.lifecycle = lifecycle;
        this.promptMapper = promptMapper;
    }

    @Override
    public Mono<List<PromptEntity>> list(Jwt jwt) {
        return ResourceExecution.blocking(readModel::prompts);
    }

    @Override
    public Mono<PageResult<PromptEntity>> listPage(
            Jwt jwt, String keyword, String status, String ownerAgent, int page, int size) {
        return ResourceExecution.blocking(() -> {
            PageQuery pageQuery = PageQuery.of(page, size);
            var query = Wrappers.<PromptEntity>lambdaQuery()
                    .and(keyword != null && !keyword.isBlank(), wrapper -> wrapper
                            .like(PromptEntity::getPromptKey, keyword.trim())
                            .or().like(PromptEntity::getDisplayName, keyword.trim())
                            .or().like(PromptEntity::getDescription, keyword.trim()))
                    .eq(status != null && !status.isBlank(),
                            PromptEntity::getStatus, status == null ? null : status.trim())
                    .apply(ownerAgent != null && !ownerAgent.isBlank(),
                            "EXISTS (SELECT 1 FROM md_agent_ref ar "
                                    + "WHERE ar.prompt_key = md_prompt.prompt_key AND ar.agent_name = {0})",
                            ownerAgent == null ? null : ownerAgent.trim());
            long total = promptMapper.selectCount(query);
            List<PromptEntity> rows = promptMapper.selectList(query
                    .orderByDesc(PromptEntity::getUpdatedAtMs)
                    .orderByAsc(PromptEntity::getPromptKey)
                    .last("LIMIT " + pageQuery.size() + " OFFSET " + pageQuery.offset()));
            return PageResult.of(rows, total, pageQuery.page(), pageQuery.size());
        });
    }

    @Override
    public Mono<PromptEntity> get(String key) {
        return ResourceExecution.blocking(() -> {
            PromptEntity prompt = readModel.prompt(key);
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
            readModel.invalidate();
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
            readModel.invalidate();
            return body;
        });
    }

    @Override
    public Mono<Void> delete(String key) {
        return ResourceExecution.blocking(() -> {
            lifecycle.delete(ResourceType.PROMPT, key, () -> store.deletePrompt(key));
            readModel.invalidate();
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

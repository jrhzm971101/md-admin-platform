package com.md.agentplatform.server.resource.impl;

import com.md.agentplatform.server.controlplane.ControlPlanePublishService.PublishResult;
import com.md.agentplatform.server.controlplane.store.ControlPlaneStore;
import com.md.agentplatform.server.controlplane.store.ResourceType;
import com.md.agentplatform.model.resource.response.ResourceVersionInfo;
import com.md.agentplatform.model.resource.entity.SkillMetaEntity;
import com.md.agentplatform.server.dataaccess.DataRoleAccessService;
import com.md.agentplatform.model.dataaccess.model.DataRoleResourceType;
import com.md.agentplatform.server.resource.ResourceAdminException;
import com.md.agentplatform.server.resource.ResourceLifecycleService;
import com.md.agentplatform.server.resource.SkillAdminService;
import com.md.agentplatform.model.resource.response.SkillDetail;
import com.md.agentplatform.model.resource.request.SkillDocument;
import io.agentscope.core.skill.AgentSkill;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.stereotype.Service;
import reactor.core.publisher.Mono;

import java.util.List;
import java.util.Map;

/** Skill 管理用例实现。 */
@Service
public class SkillAdminServiceImpl implements SkillAdminService {

    private final ControlPlaneStore store;
    private final DataRoleAccessService authorization;
    private final ResourceLifecycleService lifecycle;

    public SkillAdminServiceImpl(
            ControlPlaneStore store,
            DataRoleAccessService authorization,
            ResourceLifecycleService lifecycle) {
        this.store = store;
        this.authorization = authorization;
        this.lifecycle = lifecycle;
    }

    @Override
    public Mono<List<SkillMetaEntity>> list(Jwt jwt) {
        return ResourceExecution.blocking(() -> {
            DataRoleAccessService.AccessSnapshot access = authorization.snapshot(jwt);
            return store.listSkillMetas().stream()
                    .filter(skill -> authorization.canAccess(
                            access,
                            DataRoleResourceType.SKILL,
                            skill.getSkillName(),
                            skill.getCreatedBy()))
                    .toList();
        });
    }

    @Override
    public Mono<SkillDetail> get(String name) {
        return ResourceExecution.blocking(() -> {
            SkillMetaEntity meta = store.findSkillMeta(name);
            if (meta == null) {
                throw ResourceAdminException.notFound("skill", name);
            }
            AgentSkill content = store.findSkillContent(name);
            return new SkillDetail(
                    meta,
                    content == null || content.getSkillContent() == null ? "" : content.getSkillContent(),
                    content == null || content.getResources() == null ? Map.of() : content.getResources());
        });
    }

    @Override
    public Mono<SkillDocument> create(SkillDocument body, String operator) {
        return ResourceExecution.blocking(() -> {
            if (!store.createSkill(body.meta(), body.body(), body.resources(), operator(operator))) {
                throw ResourceAdminException.conflict("skill 已存在: " + skillName(body));
            }
            return body;
        });
    }

    @Override
    public Mono<SkillDocument> save(String name, SkillDocument body, String operator) {
        return ResourceExecution.blocking(() -> {
            if (body.meta() != null) {
                body.meta().setSkillName(name);
            }
            if (!store.saveSkill(body.meta(), body.body(), body.resources(), operator(operator))) {
                throw ResourceAdminException.notFound("skill", name);
            }
            return body;
        });
    }

    @Override
    public Mono<Void> delete(String name) {
        return ResourceExecution.blocking(() -> {
            lifecycle.delete(ResourceType.SKILL, name, () -> store.deleteSkill(name));
            return null;
        });
    }

    @Override
    public Mono<PublishResult> publish(String name, String operator, String changeNote) {
        return ResourceExecution.blocking(
                () -> lifecycle.publish(ResourceType.SKILL, name, operator, changeNote));
    }

    @Override
    public Mono<List<ResourceVersionInfo>> versions(String name) {
        return ResourceExecution.blocking(() -> lifecycle.versions(ResourceType.SKILL, name));
    }

    @Override
    public Mono<PublishResult> rollback(String name, int version, String operator) {
        return ResourceExecution.blocking(
                () -> lifecycle.rollback(ResourceType.SKILL, name, version, operator));
    }

    private static String skillName(SkillDocument body) {
        return body.meta() == null ? "(未命名)" : body.meta().getSkillName();
    }

    private static String operator(String raw) {
        return raw == null || raw.isBlank() ? "console" : raw.trim();
    }
}

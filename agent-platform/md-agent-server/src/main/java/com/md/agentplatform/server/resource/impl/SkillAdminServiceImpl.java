package com.md.agentplatform.server.resource.impl;

import com.md.agentplatform.server.controlplane.ControlPlanePublishService.PublishResult;
import com.md.agentplatform.server.controlplane.store.ControlPlaneStore;
import com.md.agentplatform.server.controlplane.store.ResourceType;
import com.md.agentplatform.model.resource.response.ResourceVersionInfo;
import com.md.agentplatform.model.resource.entity.SkillMetaEntity;
import com.md.agentplatform.model.common.response.PageResult;
import com.md.agentplatform.server.dataaccess.DataRoleAccessService;
import com.md.agentplatform.model.dataaccess.model.DataRoleResourceType;
import com.md.agentplatform.server.resource.ResourceAdminException;
import com.md.agentplatform.server.resource.ResourceLifecycleService;
import com.md.agentplatform.server.resource.SkillAdminService;
import com.md.agentplatform.server.common.PageQuery;
import com.md.agentplatform.server.controlplane.store.mapper.SkillMetaMapper;
import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import com.md.agentplatform.model.resource.response.SkillDetail;
import com.md.agentplatform.model.resource.request.SkillDocument;
import io.agentscope.core.skill.AgentSkill;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.stereotype.Service;
import reactor.core.publisher.Mono;

import java.util.List;
import java.util.Map;
import java.util.Set;

/** Skill 管理用例实现。 */
@Service
public class SkillAdminServiceImpl implements SkillAdminService {

    private final ControlPlaneStore store;
    private final DataRoleAccessService authorization;
    private final ResourceLifecycleService lifecycle;
    private final SkillMetaMapper skillMetaMapper;

    public SkillAdminServiceImpl(
            ControlPlaneStore store,
            DataRoleAccessService authorization,
            ResourceLifecycleService lifecycle,
            SkillMetaMapper skillMetaMapper) {
        this.store = store;
        this.authorization = authorization;
        this.lifecycle = lifecycle;
        this.skillMetaMapper = skillMetaMapper;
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
    public Mono<PageResult<SkillMetaEntity>> listPage(
            Jwt jwt, String keyword, String status, String ownerAgent,
            boolean orphan, int page, int size) {
        return ResourceExecution.blocking(() -> {
            PageQuery pageQuery = PageQuery.of(page, size);
            DataRoleAccessService.AccessSnapshot access = authorization.snapshot(jwt);
            var query = Wrappers.<SkillMetaEntity>lambdaQuery()
                    .and(keyword != null && !keyword.isBlank(), wrapper -> wrapper
                            .like(SkillMetaEntity::getSkillName, keyword.trim())
                            .or().like(SkillMetaEntity::getDisplayName, keyword.trim())
                            .or().like(SkillMetaEntity::getDescription, keyword.trim()))
                    .eq(status != null && !status.isBlank(),
                            SkillMetaEntity::getStatus, status == null ? null : status.trim())
                    .apply(ownerAgent != null && !ownerAgent.isBlank(),
                            "EXISTS (SELECT 1 FROM md_agent_ref ar "
                                    + "WHERE JSON_CONTAINS(ar.skill_names, "
                                    + "JSON_QUOTE(md_skill_meta.skill_name)) AND ar.agent_name = {0})",
                            ownerAgent == null ? null : ownerAgent.trim())
                    .apply(orphan,
                            "NOT EXISTS (SELECT 1 FROM md_agent_ref ar "
                                    + "WHERE JSON_CONTAINS(ar.skill_names, "
                                    + "JSON_QUOTE(md_skill_meta.skill_name)))");
            applyAccess(query, access);
            long total = skillMetaMapper.selectCount(query);
            List<SkillMetaEntity> rows = skillMetaMapper.selectList(query
                    .orderByDesc(SkillMetaEntity::getUpdatedAtMs)
                    .orderByAsc(SkillMetaEntity::getSkillName)
                    .last("LIMIT " + pageQuery.size() + " OFFSET " + pageQuery.offset()));
            return PageResult.of(rows, total, pageQuery.page(), pageQuery.size());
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

    private void applyAccess(
            com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper<SkillMetaEntity> query,
            DataRoleAccessService.AccessSnapshot access) {
        if (access.superAdmin()) {
            return;
        }
        Set<String> granted = authorization.grantedKeys(access, DataRoleResourceType.SKILL);
        String username = authorization.username(access);
        if ((username == null || username.isBlank()) && (granted == null || granted.isEmpty())) {
            query.apply("1 = 0");
            return;
        }
        query.and(wrapper -> {
            if (username != null && !username.isBlank()) {
                wrapper.eq(SkillMetaEntity::getCreatedBy, username);
            }
            if (granted != null && !granted.isEmpty()) {
                if (username != null && !username.isBlank()) {
                    wrapper.or();
                }
                wrapper.in(SkillMetaEntity::getSkillName, granted);
            }
        });
    }
}

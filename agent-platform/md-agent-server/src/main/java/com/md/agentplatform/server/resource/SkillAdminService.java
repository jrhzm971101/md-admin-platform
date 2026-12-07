package com.md.agentplatform.server.resource;

import com.md.agentplatform.model.resource.request.SkillDocument;
import com.md.agentplatform.model.resource.response.SkillDetail;
import com.md.agentplatform.model.common.response.PageResult;

import com.md.agentplatform.server.controlplane.ControlPlanePublishService.PublishResult;
import com.md.agentplatform.model.resource.response.ResourceVersionInfo;
import com.md.agentplatform.model.resource.entity.SkillMetaEntity;
import org.springframework.security.oauth2.jwt.Jwt;
import reactor.core.publisher.Mono;

import java.util.List;

/** Skill 管理用例。正文、元数据和附属文件在同一个用例中保存。 */
public interface SkillAdminService {

    Mono<List<SkillMetaEntity>> list(Jwt jwt);

    Mono<PageResult<SkillMetaEntity>> listPage(
            Jwt jwt, String keyword, String status, String ownerAgent,
            boolean orphan, int page, int size);

    Mono<SkillDetail> get(String name);

    Mono<SkillDocument> create(SkillDocument body, String operator);

    Mono<SkillDocument> save(String name, SkillDocument body, String operator);

    Mono<Void> delete(String name);

    Mono<PublishResult> publish(String name, String operator, String changeNote);

    Mono<List<ResourceVersionInfo>> versions(String name);

    Mono<PublishResult> rollback(String name, int version, String operator);
}

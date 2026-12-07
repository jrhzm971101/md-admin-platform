package com.md.agentplatform.controller.controlplane;

import com.md.agentplatform.model.resource.request.PublishResourceRequest;
import com.md.agentplatform.model.resource.request.RollbackResourceRequest;
import com.md.agentplatform.model.resource.request.SkillUpsertRequest;
import com.md.agentplatform.server.controlplane.ControlPlanePublishService.PublishResult;
import com.md.agentplatform.model.resource.response.ResourceVersionInfo;
import com.md.agentplatform.model.resource.entity.SkillMetaEntity;
import com.md.agentplatform.server.resource.SkillAdminService;
import com.md.agentplatform.model.resource.response.SkillDetail;
import com.md.agentplatform.model.resource.request.SkillDocument;
import com.md.agentplatform.model.common.response.PageResult;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import reactor.core.publisher.Mono;

import java.util.List;
import java.util.Map;

/** Skill 资源的 HTTP 协议适配层。 */
@RestController
@RequestMapping("/api/resources/skills")
public class SkillController {

    private final SkillAdminService service;

    public SkillController(SkillAdminService service) {
        this.service = service;
    }

    @GetMapping
    public Mono<PageResult<SkillMetaEntity>> list(
            @AuthenticationPrincipal Jwt jwt,
            @RequestParam(required = false) String keyword,
            @RequestParam(required = false) String status,
            @RequestParam(required = false) String ownerAgent,
            @RequestParam(defaultValue = "false") boolean orphan,
            @RequestParam(defaultValue = "1") int page,
            @RequestParam(defaultValue = "10") int size) {
        return service.listPage(jwt, keyword, status, ownerAgent, orphan, page, size);
    }

    @GetMapping("/{name}")
    @PreAuthorize("@resourceAccessAuthorizer.requireResource(authentication, 'SKILL', #name)")
    public Mono<SkillDetail> get(@PathVariable String name) {
        return service.get(name);
    }

    @PostMapping
    public Mono<SkillDocument> create(
            @RequestBody SkillUpsertRequest body,
            @RequestHeader(value = "X-Operator", required = false) String operator) {
        return service.create(document(body), operator);
    }

    @PutMapping("/{name}")
    @PreAuthorize("@resourceAccessAuthorizer.requireResource(authentication, 'SKILL', #name)")
    public Mono<SkillDocument> save(
            @PathVariable String name,
            @RequestBody SkillUpsertRequest body,
            @RequestHeader(value = "X-Operator", required = false) String operator) {
        return service.save(name, document(body), operator);
    }

    @DeleteMapping("/{name}")
    @PreAuthorize("@resourceAccessAuthorizer.requireResource(authentication, 'SKILL', #name)")
    public Mono<Map<String, String>> delete(@PathVariable String name) {
        return service.delete(name).thenReturn(Map.of("deleted", name));
    }

    @PostMapping("/{name}/publish")
    @PreAuthorize("@resourceAccessAuthorizer.requireResource(authentication, 'SKILL', #name)")
    public Mono<PublishResult> publish(
            @PathVariable String name,
            @RequestHeader(value = "X-Operator", required = false) String operator,
            @RequestBody(required = false) PublishResourceRequest body) {
        return service.publish(name, operator, body == null ? null : body.changeNote());
    }

    @GetMapping("/{name}/versions")
    @PreAuthorize("@resourceAccessAuthorizer.requireResource(authentication, 'SKILL', #name)")
    public Mono<List<ResourceVersionInfo>> versions(@PathVariable String name) {
        return service.versions(name);
    }

    @PostMapping("/{name}/rollback")
    @PreAuthorize("@resourceAccessAuthorizer.requireResource(authentication, 'SKILL', #name)")
    public Mono<PublishResult> rollback(
            @PathVariable String name,
            @RequestBody RollbackResourceRequest body,
            @RequestHeader(value = "X-Operator", required = false) String operator) {
        return service.rollback(name, body.version(), operator);
    }

    private static SkillDocument document(SkillUpsertRequest body) {
        return new SkillDocument(body.meta(), body.body(), body.resources());
    }
}

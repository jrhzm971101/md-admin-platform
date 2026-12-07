package com.md.agentplatform.controller.controlplane;

import com.md.agentplatform.model.resource.request.PublishResourceRequest;
import com.md.agentplatform.model.resource.request.RollbackResourceRequest;
import com.md.agentplatform.server.controlplane.ControlPlanePublishService.PublishResult;
import com.md.agentplatform.model.resource.response.ResourceVersionInfo;
import com.md.agentplatform.model.resource.entity.PromptEntity;
import com.md.agentplatform.model.common.response.PageResult;
import com.md.agentplatform.server.resource.PromptAdminService;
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

/** Prompt 资源的 HTTP 协议适配层。 */
@RestController
@RequestMapping("/api/resources/prompts")
public class PromptController {

    private final PromptAdminService service;

    public PromptController(PromptAdminService service) {
        this.service = service;
    }

    @GetMapping
    public Mono<PageResult<PromptEntity>> list(
            @AuthenticationPrincipal Jwt jwt,
            @RequestParam(required = false) String keyword,
            @RequestParam(required = false) String status,
            @RequestParam(required = false) String ownerAgent,
            @RequestParam(defaultValue = "1") int page,
            @RequestParam(defaultValue = "10") int size) {
        return service.listPage(jwt, keyword, status, ownerAgent, page, size);
    }

    @GetMapping("/{key}")
    @PreAuthorize("@resourceAccessAuthorizer.requireResource(authentication, 'PROMPT', #key)")
    public Mono<PromptEntity> get(@PathVariable String key) {
        return service.get(key);
    }

    @PostMapping
    public Mono<PromptEntity> create(
            @RequestBody PromptEntity body,
            @RequestHeader(value = "X-Operator", required = false) String operator) {
        return service.create(body, operator);
    }

    @PutMapping("/{key}")
    @PreAuthorize("@resourceAccessAuthorizer.requireResource(authentication, 'PROMPT', #key)")
    public Mono<PromptEntity> save(
            @PathVariable String key,
            @RequestBody PromptEntity body,
            @RequestHeader(value = "X-Operator", required = false) String operator) {
        return service.save(key, body, operator);
    }

    @DeleteMapping("/{key}")
    @PreAuthorize("@resourceAccessAuthorizer.requireResource(authentication, 'PROMPT', #key)")
    public Mono<Map<String, String>> delete(@PathVariable String key) {
        return service.delete(key).thenReturn(Map.of("deleted", key));
    }

    @PostMapping("/{key}/publish")
    @PreAuthorize("@resourceAccessAuthorizer.requireResource(authentication, 'PROMPT', #key)")
    public Mono<PublishResult> publish(
            @PathVariable String key,
            @RequestHeader(value = "X-Operator", required = false) String operator,
            @RequestBody(required = false) PublishResourceRequest body) {
        return service.publish(key, operator, body == null ? null : body.changeNote());
    }

    @GetMapping("/{key}/versions")
    @PreAuthorize("@resourceAccessAuthorizer.requireResource(authentication, 'PROMPT', #key)")
    public Mono<List<ResourceVersionInfo>> versions(@PathVariable String key) {
        return service.versions(key);
    }

    @PostMapping("/{key}/rollback")
    @PreAuthorize("@resourceAccessAuthorizer.requireResource(authentication, 'PROMPT', #key)")
    public Mono<PublishResult> rollback(
            @PathVariable String key,
            @RequestBody RollbackResourceRequest body,
            @RequestHeader(value = "X-Operator", required = false) String operator) {
        return service.rollback(key, body.version(), operator);
    }
}

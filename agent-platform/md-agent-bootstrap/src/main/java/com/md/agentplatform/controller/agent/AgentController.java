package com.md.agentplatform.controller.agent;

import com.md.agentplatform.server.agent.AgentAdminService;
import com.md.agentplatform.model.agent.response.AgentOptionView;
import com.md.agentplatform.model.agent.response.AgentRowView;
import com.md.agentplatform.model.common.response.PageResult;
import com.md.agentplatform.model.agent.model.ToolMeta;
import com.md.agentplatform.model.common.request.PublishRequest;
import com.md.agentplatform.model.common.request.RollbackRequest;
import com.md.agentplatform.server.controlplane.ControlPlanePublishService.PublishResult;
import com.md.agentplatform.model.agent.model.AgentDefinitionBundle;
import com.md.agentplatform.model.resource.response.ResourceVersionInfo;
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
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import reactor.core.publisher.Mono;

import java.util.List;
import java.util.Map;

/**
 * Agent 治理接口。
 *
 * <p>Controller 只负责 HTTP 协议适配、权限注解和响应映射。业务编排全部由
 * {@link AgentAdminService} 完成，禁止在这里直接访问 Store、Validator 或 AgentManager。
 */
@RestController
@RequestMapping("/api/agents")
public class AgentController {

    private final AgentAdminService service;

    public AgentController(AgentAdminService service) {
        this.service = service;
    }

    @GetMapping
    public Mono<PageResult<AgentRowView>> list(
            @AuthenticationPrincipal Jwt jwt,
            @RequestParam(required = false) String keyword,
            @RequestParam(required = false) String agentType,
            @RequestParam(required = false) String status,
            @RequestParam(required = false) String category,
            @RequestParam(defaultValue = "1") int page,
            @RequestParam(defaultValue = "10") int size) {
        return service.listPage(jwt, keyword, agentType, status, category, page, size);
    }

    /** 选择器专用：一次返回全部可访问 Agent，不接收分页参数，也不加载完整配置束。 */
    @GetMapping("/options")
    public Mono<List<AgentOptionView>> options(@AuthenticationPrincipal Jwt jwt) {
        return service.listOptions(jwt);
    }

    @GetMapping("/tools/available")
    public Mono<List<ToolMeta>> availableTools(@AuthenticationPrincipal Jwt jwt) {
        return service.availableTools(jwt);
    }

    @GetMapping("/{name}")
    public Mono<AgentDefinitionBundle> detail(@PathVariable String name) {
        return service.detail(name);
    }

    @GetMapping("/{name}/versions")
    public Mono<List<ResourceVersionInfo>> versions(@PathVariable String name) {
        return service.versions(name);
    }

    @PostMapping
    @PreAuthorize("@resourceAccessAuthorizer.hasPlatformPermission(authentication, 'agent:manage')")
    public Mono<AgentDefinitionBundle> create(
            @RequestBody AgentDefinitionBundle body,
            @RequestHeader(value = "X-Operator", required = false) String operator) {
        return service.create(body, operator);
    }

    @PutMapping("/{name}")
    @PreAuthorize("@resourceAccessAuthorizer.requireResource(authentication, 'AGENT', #name)")
    public Mono<AgentDefinitionBundle> save(
            @PathVariable String name,
            @RequestBody AgentDefinitionBundle body,
            @RequestHeader(value = "X-Operator", required = false) String operator) {
        return service.save(name, body, operator);
    }

    @DeleteMapping("/{name}")
    @PreAuthorize("@resourceAccessAuthorizer.requireResource(authentication, 'AGENT', #name)")
    public Mono<Map<String, String>> delete(@PathVariable String name) {
        return service.delete(name).thenReturn(Map.of("deleted", name));
    }

    @PostMapping("/{name}/publish")
    @PreAuthorize("@resourceAccessAuthorizer.requireResource(authentication, 'AGENT', #name)")
    public Mono<PublishResult> publish(
            @PathVariable String name,
            @RequestHeader(value = "X-Operator", required = false) String operator,
            @RequestBody(required = false) PublishRequest body) {
        return service.publish(name, operator, body == null ? null : body.changeNote());
    }

    @PostMapping("/{name}/rollback")
    @PreAuthorize("@resourceAccessAuthorizer.requireResource(authentication, 'AGENT', #name)")
    public Mono<PublishResult> rollback(
            @PathVariable String name,
            @RequestBody RollbackRequest body,
            @RequestHeader(value = "X-Operator", required = false) String operator) {
        return service.rollback(name, body.version(), operator);
    }

    @PostMapping("/{name}/reload")
    @PreAuthorize("@resourceAccessAuthorizer.requireResource(authentication, 'AGENT', #name)")
    public Mono<Map<String, String>> reload(@PathVariable String name) {
        return service.reload(name).map(reloaded -> Map.of("reloaded", reloaded));
    }

    @PostMapping("/reload-all")
    @PreAuthorize("@resourceAccessAuthorizer.hasPlatformPermission(authentication, 'agent:manage')")
    public Mono<Map<String, Integer>> reloadAll() {
        return service.reloadAll().map(agentCount -> Map.of("agentCount", agentCount));
    }

}

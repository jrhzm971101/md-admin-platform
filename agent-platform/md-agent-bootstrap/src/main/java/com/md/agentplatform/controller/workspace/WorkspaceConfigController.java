package com.md.agentplatform.controller.workspace;

import com.md.agentplatform.model.dataaccess.model.DataRoleResourceType;
import com.md.agentplatform.model.workspace.request.WorkspaceConfigRequests;
import com.md.agentplatform.model.workspace.response.WorkspaceConfigViews;
import com.md.agentplatform.server.dataaccess.DataRoleAccessService;
import com.md.agentplatform.server.workspace.WorkspaceConfigService;
import com.md.agentplatform.model.common.response.PageResult;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import reactor.core.publisher.Mono;
import reactor.core.scheduler.Schedulers;

import java.util.List;
import java.util.function.Supplier;

/**
 * TOS 工作区配置维护接口。
 *
 * <p>该接口只管理可维护配置（AGENTS.md、tools.json、subagents、knowledge），不直接访问
 * 某个运行中的 Sandbox。保存后新 revision 在下一次 Agent 调用前自动同步。
 */
@RestController
@RequestMapping("/api/workspace/config")
public class WorkspaceConfigController {

    private final WorkspaceConfigService service;
    private final DataRoleAccessService authorization;

    public WorkspaceConfigController(
            WorkspaceConfigService service,
            DataRoleAccessService authorization) {
        this.service = service;
        this.authorization = authorization;
    }

    @GetMapping("/agents")
    public Mono<PageResult<WorkspaceConfigViews.AgentRow>> agents(
            @AuthenticationPrincipal Jwt jwt,
            @RequestParam(required = false) String keyword,
            @RequestParam(defaultValue = "1") int page,
            @RequestParam(defaultValue = "10") int size) {
        return blocking(() -> {
            DataRoleAccessService.AccessSnapshot access = authorization.snapshot(jwt);
            return service.listAgentsPage(
                    keyword,
                    page,
                    size,
                    authorization.username(access),
                    authorization.grantedKeys(access, DataRoleResourceType.AGENT),
                    access.superAdmin());
        });
    }

    @GetMapping("/files")
    @PreAuthorize("@resourceAccessAuthorizer.requireResource(authentication, 'AGENT', #agentName)")
    public Mono<WorkspaceConfigViews.DirectoryView> files(
            @RequestParam("agentName") String agentName,
            @RequestParam(value = "scopeType", defaultValue = "AGENT") String scopeType,
            @RequestParam(value = "scopeId", required = false) String scopeId,
            @RequestParam(value = "path", required = false) String path) {
        return blocking(() -> service.list(agentName, scopeType, scopeId, path));
    }

    @GetMapping("/file")
    @PreAuthorize("@resourceAccessAuthorizer.requireResource(authentication, 'AGENT', #agentName)")
    public Mono<WorkspaceConfigViews.FileView> file(
            @RequestParam("agentName") String agentName,
            @RequestParam(value = "scopeType", defaultValue = "AGENT") String scopeType,
            @RequestParam(value = "scopeId", required = false) String scopeId,
            @RequestParam("path") String path) {
        return blocking(() -> service.read(agentName, scopeType, scopeId, path));
    }

    @PutMapping("/file")
    @PreAuthorize("@resourceAccessAuthorizer.requireResource(authentication, 'AGENT', #request.agentName)")
    public Mono<WorkspaceConfigViews.SaveResult> save(
            @RequestBody WorkspaceConfigRequests.SaveRequest request,
            @RequestHeader(value = "X-Operator", required = false) String operator) {
        return blocking(() -> service.save(
                request.agentName(), request.scopeType(), request.scopeId(),
                request.path(), request.content(), request.expectedVersion(),
                operator, request.changeNote()));
    }

    @DeleteMapping("/file")
    @PreAuthorize("@resourceAccessAuthorizer.requireResource(authentication, 'AGENT', #agentName)")
    public Mono<WorkspaceConfigViews.DeleteResult> delete(
            @RequestParam("agentName") String agentName,
            @RequestParam(value = "scopeType", defaultValue = "AGENT") String scopeType,
            @RequestParam(value = "scopeId", required = false) String scopeId,
            @RequestParam("path") String path,
            @RequestHeader(value = "X-Operator", required = false) String operator) {
        return blocking(() -> service.delete(
                agentName, scopeType, scopeId, path, operator));
    }

    @GetMapping("/versions")
    @PreAuthorize("@resourceAccessAuthorizer.requireResource(authentication, 'AGENT', #agentName)")
    public Mono<List<WorkspaceConfigViews.VersionRow>> versions(
            @RequestParam("agentName") String agentName,
            @RequestParam(value = "scopeType", defaultValue = "AGENT") String scopeType,
            @RequestParam(value = "scopeId", required = false) String scopeId,
            @RequestParam("path") String path,
            @RequestParam(value = "limit", defaultValue = "50") int limit) {
        return blocking(() -> service.versions(agentName, scopeType, scopeId, path, limit));
    }

    @GetMapping("/diff")
    @PreAuthorize("@resourceAccessAuthorizer.requireResource(authentication, 'AGENT', #agentName)")
    public Mono<WorkspaceConfigViews.DiffView> diff(
            @RequestParam("agentName") String agentName,
            @RequestParam(value = "scopeType", defaultValue = "AGENT") String scopeType,
            @RequestParam(value = "scopeId", required = false) String scopeId,
            @RequestParam("path") String path,
            @RequestParam("fromVersionId") String fromVersionId,
            @RequestParam("toVersionId") String toVersionId) {
        return blocking(() -> service.diff(
                agentName, scopeType, scopeId, path, fromVersionId, toVersionId));
    }

    @PostMapping("/rollback")
    @PreAuthorize("@resourceAccessAuthorizer.requireResource(authentication, 'AGENT', #request.agentName)")
    public Mono<WorkspaceConfigViews.SaveResult> rollback(
            @RequestBody WorkspaceConfigRequests.RollbackRequest request,
            @RequestHeader(value = "X-Operator", required = false) String operator) {
        return blocking(() -> service.rollback(
                request.agentName(), request.scopeType(), request.scopeId(), request.path(),
                request.versionId(), request.expectedVersion(), operator, request.changeNote()));
    }

    @PostMapping("/migrate")
    @PreAuthorize("@resourceAccessAuthorizer.requireResource(authentication, 'AGENT', #request.agentName)")
    public Mono<WorkspaceConfigViews.MigrationResult> migrate(
            @RequestBody WorkspaceConfigRequests.MigrateRequest request,
            @RequestHeader(value = "X-Operator", required = false) String operator) {
        return blocking(() -> service.migrate(
                request.agentName(), request.source(), request.dryRun(), operator));
    }

    private static <T> Mono<T> blocking(Supplier<T> work) {
        return Mono.fromCallable(work::get).subscribeOn(Schedulers.boundedElastic());
    }
}

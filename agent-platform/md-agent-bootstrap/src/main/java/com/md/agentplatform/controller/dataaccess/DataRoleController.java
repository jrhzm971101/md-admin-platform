package com.md.agentplatform.controller.dataaccess;

import com.md.agentplatform.server.controlplane.store.ControlPlaneValidationException;
import com.md.agentplatform.server.dataaccess.DataRoleAdminService;
import com.md.agentplatform.server.dataaccess.DataRoleViews;
import com.md.agentplatform.server.dataaccess.DataRoleAccessService;
import org.springframework.http.ResponseEntity;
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
import org.springframework.web.bind.annotation.RestController;
import reactor.core.publisher.Mono;
import reactor.core.scheduler.Schedulers;

import java.util.List;
import java.util.Map;
import java.util.function.Supplier;

/** Agent 本地数据角色与资源访问关系。 */
@RestController
@RequestMapping("/api/data-roles")
public class DataRoleController {

    private final DataRoleAdminService service;
    private final DataRoleAccessService authorization;

    public DataRoleController(DataRoleAdminService service, DataRoleAccessService authorization) {
        this.service = service;
        this.authorization = authorization;
    }

    @GetMapping
    public Mono<List<DataRoleViews.RoleView>> list(@AuthenticationPrincipal Jwt jwt) {
        return blocking(() -> {
            authorization.requirePermission(jwt, "access:resource_grant:manage");
            return service.list();
        });
    }

    @GetMapping("/resources")
    public Mono<List<DataRoleViews.ResourceOption>> resources(
            @RequestHeader(value = "X-Operator", required = false) String operator,
            @AuthenticationPrincipal Jwt jwt) {
        return blocking(() -> {
            authorization.requirePermission(jwt, "access:resource_grant:manage");
            return service.resourceOptions(operator);
        });
    }

    @GetMapping("/{roleKey}")
    public Mono<ResponseEntity<?>> detail(@PathVariable String roleKey,
                                          @AuthenticationPrincipal Jwt jwt) {
        return blocking(() -> {
            authorization.requirePermission(jwt, "access:resource_grant:manage");
            DataRoleViews.RoleView role = service.find(roleKey);
            return role == null
                    ? ResponseEntity.status(404).body(Map.of("error", "数据角色不存在: " + roleKey))
                    : ResponseEntity.ok(role);
        });
    }

    @PostMapping
    public Mono<ResponseEntity<?>> create(
            @RequestBody DataRoleViews.RoleUpsert body,
            @RequestHeader(value = "X-Operator", required = false) String operator,
            @AuthenticationPrincipal Jwt jwt) {
        return blocking(() -> {
            authorization.requirePermission(jwt, "access:resource_grant:manage");
            try {
                if (!service.create(body, operator)) {
                    return ResponseEntity.status(409)
                            .body(Map.of("error", "数据角色已存在: " + body.roleKey()));
                }
                return ResponseEntity.ok(service.find(body.roleKey()));
            } catch (ControlPlaneValidationException e) {
                return ResponseEntity.badRequest().body(Map.of("error", e.getMessage()));
            }
        });
    }

    @PutMapping("/{roleKey}")
    public Mono<ResponseEntity<?>> update(
            @PathVariable String roleKey,
            @RequestBody DataRoleViews.RoleUpsert body,
            @RequestHeader(value = "X-Operator", required = false) String operator,
            @AuthenticationPrincipal Jwt jwt) {
        return blocking(() -> {
            authorization.requirePermission(jwt, "access:resource_grant:manage");
            try {
                if (!service.update(roleKey, body, operator)) {
                    return ResponseEntity.status(404)
                            .body(Map.of("error", "数据角色不存在: " + roleKey));
                }
                return ResponseEntity.ok(service.find(roleKey));
            } catch (ControlPlaneValidationException e) {
                return ResponseEntity.badRequest().body(Map.of("error", e.getMessage()));
            }
        });
    }

    @DeleteMapping("/{roleKey}")
    public Mono<ResponseEntity<?>> delete(@PathVariable String roleKey,
                                          @AuthenticationPrincipal Jwt jwt) {
        return blocking(() -> {
            authorization.requirePermission(jwt, "access:resource_grant:manage");
            try {
                service.delete(roleKey);
                return ResponseEntity.ok(Map.of("deleted", roleKey));
            } catch (ControlPlaneValidationException e) {
                return ResponseEntity.status(404).body(Map.of("error", e.getMessage()));
            }
        });
    }

    private static <T> Mono<T> blocking(Supplier<T> work) {
        return Mono.fromCallable(work::get).subscribeOn(Schedulers.boundedElastic());
    }
}

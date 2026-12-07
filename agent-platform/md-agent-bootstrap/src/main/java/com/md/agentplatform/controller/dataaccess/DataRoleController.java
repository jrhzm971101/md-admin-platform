package com.md.agentplatform.controller.dataaccess;

import com.md.agentplatform.model.dataaccess.request.DataRoleUpsertRequest;
import com.md.agentplatform.model.common.exception.ControlPlaneValidationException;
import com.md.agentplatform.server.dataaccess.DataRoleAdminService;
import com.md.agentplatform.model.dataaccess.response.DataRoleViews;
import com.md.agentplatform.model.common.response.PageResult;
import org.springframework.http.ResponseEntity;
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
import reactor.core.scheduler.Schedulers;

import java.util.List;
import java.util.Map;
import java.util.function.Supplier;

/** Agent 本地数据角色与资源访问关系。 */
@RestController
@RequestMapping("/api/data-roles")
public class DataRoleController {

    private final DataRoleAdminService service;

    public DataRoleController(DataRoleAdminService service) {
        this.service = service;
    }

    @GetMapping
    public Mono<PageResult<DataRoleViews.RoleView>> list(
            @RequestParam(required = false) String keyword,
            @RequestParam(defaultValue = "1") int page,
            @RequestParam(defaultValue = "10") int size) {
        return blocking(() -> service.listPage(keyword, page, size));
    }

    @GetMapping("/resources")
    public Mono<List<DataRoleViews.ResourceOption>> resources(
            @RequestHeader(value = "X-Operator", required = false) String operator) {
        return blocking(() -> service.resourceOptions(operator));
    }

    @GetMapping("/{roleKey}")
    public Mono<ResponseEntity<?>> detail(@PathVariable String roleKey) {
        return blocking(() -> {
            DataRoleViews.RoleView role = service.find(roleKey);
            return role == null
                    ? ResponseEntity.status(404).body(Map.of("error", "数据角色不存在: " + roleKey))
                    : ResponseEntity.ok(role);
        });
    }

    @PostMapping
    public Mono<ResponseEntity<?>> create(
            @RequestBody DataRoleUpsertRequest body,
            @RequestHeader(value = "X-Operator", required = false) String operator) {
        return blocking(() -> {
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
            @RequestBody DataRoleUpsertRequest body,
            @RequestHeader(value = "X-Operator", required = false) String operator) {
        return blocking(() -> {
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
    public Mono<ResponseEntity<?>> delete(@PathVariable String roleKey) {
        return blocking(() -> {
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

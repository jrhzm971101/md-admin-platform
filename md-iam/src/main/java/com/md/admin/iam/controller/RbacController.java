package com.md.admin.iam.controller;

import com.md.admin.common.core.api.R;
import com.md.admin.iam.service.RbacAccessGuard;
import com.md.admin.iam.service.RbacService;
import com.md.admin.iam.service.RbacViews;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import reactor.core.publisher.Mono;
import reactor.core.scheduler.Schedulers;

import java.util.List;
import java.util.function.Supplier;

/** IAM 平台角色、权限和成员角色管理。 */
@RestController
@RequestMapping("/iam")
public class RbacController {

    private final RbacService rbacService;
    private final RbacAccessGuard accessGuard;

    public RbacController(RbacService rbacService, RbacAccessGuard accessGuard) {
        this.rbacService = rbacService;
        this.accessGuard = accessGuard;
    }

    public record RolePermissionsReq(List<Long> permissionIds) {
    }

    public record MemberRolesReq(String platform, List<String> roleCodes) {
    }

    @GetMapping("/permissions")
    public Mono<R<List<RbacViews.PermissionView>>> permissions(
            @RequestParam(required = false) String platform,
            @AuthenticationPrincipal Jwt jwt) {
        accessGuard.requireRoleRead(jwt, platform);
        return blocking(() -> R.ok(rbacService.listPermissions(platform)));
    }

    @GetMapping("/roles")
    public Mono<R<List<RbacViews.RoleView>>> roles(
            @RequestParam String platform,
            @AuthenticationPrincipal Jwt jwt) {
        accessGuard.requireRoleRead(jwt, platform);
        return blocking(() -> R.ok(rbacService.listRoles(platform)));
    }

    @PostMapping("/roles")
    public Mono<R<RbacViews.RoleView>> createRole(
            @RequestBody RbacViews.RoleUpsert input,
            @AuthenticationPrincipal Jwt jwt) {
        accessGuard.requireRoleManage(jwt, input.platform());
        return blocking(() -> R.ok(rbacService.createRole(input)));
    }

    @DeleteMapping("/roles/{roleId}")
    public Mono<R<Void>> deleteRole(
            @PathVariable Long roleId,
            @AuthenticationPrincipal Jwt jwt) {
        return blocking(() -> {
            accessGuard.requireRoleManage(jwt, rbacService.rolePlatform(roleId));
            rbacService.deleteRole(roleId);
            return R.ok();
        });
    }

    @PutMapping("/roles/{roleId}")
    public Mono<R<RbacViews.RoleView>> updateRole(
            @PathVariable Long roleId,
            @RequestBody RbacViews.RoleUpsert input,
            @AuthenticationPrincipal Jwt jwt) {
        accessGuard.requireRoleManage(jwt, input.platform());
        return blocking(() -> R.ok(rbacService.updateRole(roleId, input)));
    }

    @PutMapping("/roles/{roleId}/permissions")
    public Mono<R<RbacViews.RoleView>> setRolePermissions(
            @PathVariable Long roleId,
            @RequestBody RolePermissionsReq input,
            @AuthenticationPrincipal Jwt jwt) {
        return blocking(() -> {
            String platform = rbacService.rolePlatform(roleId);
            accessGuard.requireRoleManage(jwt, platform);
            RbacViews.RoleView current = rbacService.listRoles(platform).stream()
                    .filter(role -> role.id().equals(roleId))
                    .findFirst()
                    .orElseThrow();
            return R.ok(rbacService.updateRole(
                    roleId,
                    new RbacViews.RoleUpsert(
                            current.platform(), current.code(), current.name(), current.description(),
                            input.permissionIds(), current.status() == 1)));
        });
    }

    @PostMapping("/permissions")
    public Mono<R<RbacViews.PermissionView>> createPermission(
            @RequestBody RbacViews.PermissionUpsert input,
            @AuthenticationPrincipal Jwt jwt) {
        accessGuard.requireRoleManage(jwt, input.platform());
        return blocking(() -> R.ok(rbacService.createPermission(input)));
    }

    @PutMapping("/permissions/{permissionId}")
    public Mono<R<RbacViews.PermissionView>> updatePermission(
            @PathVariable Long permissionId,
            @RequestBody RbacViews.PermissionUpsert input,
            @AuthenticationPrincipal Jwt jwt) {
        return blocking(() -> {
            accessGuard.requireRoleManage(jwt, input.platform());
            return R.ok(rbacService.updatePermission(permissionId, input));
        });
    }

    @DeleteMapping("/permissions/{permissionId}")
    public Mono<R<Void>> deletePermission(
            @PathVariable Long permissionId,
            @AuthenticationPrincipal Jwt jwt) {
        return blocking(() -> {
            accessGuard.requireRoleManage(jwt, rbacService.permissionPlatform(permissionId));
            rbacService.deletePermission(permissionId);
            return R.ok();
        });
    }

    @GetMapping("/members")
    public Mono<R<List<RbacViews.MemberView>>> members(
            @RequestParam String platform,
            @AuthenticationPrincipal Jwt jwt) {
        accessGuard.requireRoleRead(jwt, platform);
        return blocking(() -> R.ok(rbacService.listMembers(platform)));
    }

    @GetMapping("/users/{userId}/access")
    public Mono<R<RbacViews.AccessView>> userAccess(
            @PathVariable Long userId,
            @RequestParam(required = false) String platform,
            @AuthenticationPrincipal Jwt jwt) {
        return blocking(() -> {
            accessGuard.requireUserAccessRead(jwt, platform);
            return R.ok(rbacService.userAccess(userId));
        });
    }

    @PutMapping("/members/{userId}/roles")
    public Mono<R<RbacViews.AccessView>> setMemberRoles(
            @PathVariable Long userId,
            @RequestBody MemberRolesReq input,
            @AuthenticationPrincipal Jwt jwt) {
        accessGuard.requireRoleManage(jwt, input.platform());
        return blocking(() -> R.ok(
                rbacService.setUserRoles(userId, input.platform(), input.roleCodes())));
    }

    private static <T> Mono<T> blocking(Supplier<T> work) {
        return Mono.fromCallable(work::get).subscribeOn(Schedulers.boundedElastic());
    }
}

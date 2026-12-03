package com.md.admin.iam.controller;

import com.md.admin.common.core.api.R;
import com.md.admin.common.core.api.ResultCode;
import com.md.admin.common.core.exception.BizException;
import com.md.admin.iam.service.RbacAccessGuard;
import com.md.admin.iam.service.RbacService;
import com.md.admin.iam.service.User;
import com.md.admin.iam.service.UserService;
import com.md.admin.iam.service.UserView;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import reactor.core.publisher.Mono;
import reactor.core.scheduler.Schedulers;

import java.util.List;
import java.util.function.Supplier;

/**
 * 全局用户与平台成员管理。权限来自 Personnel 平台的 RBAC 权限码；
 * 全局 ADMIN/SUPER_ADMIN 账号仍只有 SUPER_ADMIN 可以创建或修改。
 */
@RestController
@RequestMapping("/user/users")
public class UserController {

    private final UserService userService;
    private final PasswordEncoder passwordEncoder;
    private final RbacAccessGuard accessGuard;
    private final RbacService rbacService;

    public UserController(
            UserService userService,
            PasswordEncoder passwordEncoder,
            RbacAccessGuard accessGuard,
            RbacService rbacService) {
        this.userService = userService;
        this.passwordEncoder = passwordEncoder;
        this.accessGuard = accessGuard;
        this.rbacService = rbacService;
    }

    public record CreateUserReq(String username, String password, String displayName, String role) {
    }

    public record MembershipReq(String platform, List<String> roleCodes) {
    }

    public record UpdateUserReq(String displayName, Integer status) {
    }

    public record PasswordReq(String password) {
    }

    @GetMapping
    public Mono<R<List<UserView>>> list(@AuthenticationPrincipal Jwt jwt) {
        accessGuard.requireUserRead(jwt);
        return blocking(() -> R.ok(userService.listUsers()));
    }

    @PostMapping
    public Mono<R<Void>> create(
            @RequestBody CreateUserReq req,
            @AuthenticationPrincipal Jwt jwt) {
        accessGuard.requireUserManage(jwt);
        return blocking(() -> {
            if (req == null || req.username() == null || req.username().isBlank()) {
                throw new BizException("用户名不能为空");
            }
            if (req.password() == null || req.password().length() < 8) {
                throw new BizException("密码至少 8 位");
            }
            String role = req.role() == null || req.role().isBlank()
                    ? "VIEWER"
                    : req.role().trim().toUpperCase();
            if (!"VIEWER".equals(role) && !accessGuard.isSuperAdmin(jwt)) {
                throw new BizException(ResultCode.FORBIDDEN.code(), "只有 SUPER_ADMIN 可以创建全局管理员");
            }
            userService.create(req.username().trim(), passwordEncoder.encode(req.password()),
                    req.displayName() == null ? req.username() : req.displayName(), role);
            return R.ok();
        });
    }

    @PostMapping("/{userId}/membership")
    public Mono<R<Void>> addMembership(
            @PathVariable Long userId,
            @RequestBody MembershipReq req,
            @AuthenticationPrincipal Jwt jwt) {
        accessGuard.requireMembershipManage(jwt);
        return blocking(() -> {
            requireManageableUser(userId, jwt);
            rbacService.grantMembership(userId, req.platform(), req.roleCodes());
            return R.ok();
        });
    }

    @PutMapping("/{userId}")
    public Mono<R<UserView>> update(
            @PathVariable Long userId,
            @RequestBody UpdateUserReq req,
            @AuthenticationPrincipal Jwt jwt) {
        accessGuard.requireUserManage(jwt);
        return blocking(() -> {
            requireManageableUser(userId, jwt);
            return R.ok(userService.updateUser(userId, req.displayName(), req.status()));
        });
    }

    @PutMapping("/{userId}/password")
    public Mono<R<Void>> resetPassword(
            @PathVariable Long userId,
            @RequestBody PasswordReq req,
            @AuthenticationPrincipal Jwt jwt) {
        accessGuard.requireUserManage(jwt);
        return blocking(() -> {
            requireManageableUser(userId, jwt);
            if (req == null || req.password() == null || req.password().length() < 8) {
                throw new BizException("密码至少 8 位");
            }
            userService.updatePassword(userId, passwordEncoder.encode(req.password()));
            return R.ok();
        });
    }

    @DeleteMapping("/{userId}/membership/{platform}")
    public Mono<R<Void>> removeMembership(
            @PathVariable Long userId,
            @PathVariable String platform,
            @AuthenticationPrincipal Jwt jwt) {
        accessGuard.requireMembershipManage(jwt);
        return blocking(() -> {
            requireManageableUser(userId, jwt);
            rbacService.removeMembership(userId, platform);
            return R.ok();
        });
    }

    @DeleteMapping("/{userId}")
    public Mono<R<Void>> delete(
            @PathVariable Long userId,
            @AuthenticationPrincipal Jwt jwt) {
        accessGuard.requireUserManage(jwt);
        return blocking(() -> {
            requireManageableUser(userId, jwt);
            if (jwt != null && String.valueOf(userId).equals(jwt.getSubject())) {
                throw new BizException("不能删除当前登录账号");
            }
            userService.deleteUser(userId);
            return R.ok();
        });
    }

    private User requireManageableUser(Long userId, Jwt jwt) {
        User target = userService.findById(userId);
        if (target == null) {
            throw new BizException("用户不存在: " + userId);
        }
        if (!accessGuard.isSuperAdmin(jwt)
                && ("ADMIN".equals(target.role()) || "SUPER_ADMIN".equals(target.role()))) {
            throw new BizException(ResultCode.FORBIDDEN.code(), "只有 SUPER_ADMIN 可以修改全局管理员");
        }
        return target;
    }

    private static <T> Mono<T> blocking(Supplier<T> work) {
        return Mono.fromCallable(work::get).subscribeOn(Schedulers.boundedElastic());
    }
}

package com.md.admin.iam.controller;

import com.md.admin.common.core.api.R;
import com.md.admin.iam.service.UserService;
import com.md.admin.iam.service.UserView;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;

/**
 * 用户与平台成员管理（SUPER_ADMIN/ADMIN 可见；写操作限 SUPER_ADMIN）。
 * 注：与统一网关结合时，该组端点会挂到 /user/** 前缀后。
 */
@RestController
@RequestMapping("/user/users")
public class UserController {

    private final UserService userService;
    private final PasswordEncoder passwordEncoder;

    public UserController(UserService userService, PasswordEncoder passwordEncoder) {
        this.userService = userService;
        this.passwordEncoder = passwordEncoder;
    }

    public record CreateUserReq(String username, String password, String displayName, String role) {
    }

    public record MembershipReq(String platform, String role) {
    }

    @GetMapping
    @PreAuthorize("hasAnyRole('SUPER_ADMIN','ADMIN')")
    public R<List<UserView>> list() {
        return R.ok(userService.listUsers());
    }

    @PostMapping
    @PreAuthorize("hasRole('SUPER_ADMIN')")
    public R<Void> create(@RequestBody CreateUserReq req) {
        String role = req.role() == null || req.role().isBlank() ? "VIEWER" : req.role();
        userService.create(req.username(), passwordEncoder.encode(req.password()),
                req.displayName() == null ? req.username() : req.displayName(), role);
        return R.ok();
    }

    @PostMapping("/{userId}/membership")
    @PreAuthorize("hasRole('SUPER_ADMIN')")
    public R<Void> addMembership(@PathVariable Long userId, @RequestBody MembershipReq req) {
        userService.setPlatformMembership(userId, req.platform(), req.role());
        return R.ok();
    }
}

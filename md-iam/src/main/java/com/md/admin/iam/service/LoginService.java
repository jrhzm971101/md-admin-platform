package com.md.admin.iam.service;

import com.md.admin.iam.security.JwtKeyStore;
import com.md.admin.iam.security.JwtService;
import com.md.admin.iam.security.TokenSubject;
import org.springframework.stereotype.Service;

import java.util.List;
import java.util.Map;

/**
 * 访问票的签发出口：任何登录方式（密码/企微/飞书/刷新）拿到 {@link User} 后都走这里。
 * 刷新票的签发不在这里 —— 它是有状态资源，归 {@link RefreshTokenService} 管。
 *
 * <p>每次签发都重新读一遍用户的平台成员：换票时角色可能已经变了，
 * 拿旧快照续期等于把已经撤掉的权限又续了 30 分钟。
 */
@Service
public class LoginService {

    private final UserService userService;
    private final RbacService rbacService;
    private final JwtService jwtService;
    private final JwtKeyStore keyStore;

    public LoginService(UserService userService, RbacService rbacService,
                        JwtService jwtService, JwtKeyStore keyStore) {
        this.userService = userService;
        this.rbacService = rbacService;
        this.jwtService = jwtService;
        this.keyStore = keyStore;
    }

    public record IssuedAccess(String token, long expiresIn, List<String> platforms) {
    }

    public IssuedAccess issueAccess(User user, String authProvider) {
        // 一次查询拿到"能进哪些平台 + 每个平台内的角色"，避免两个方法各查一次库，
        // 也避免"两次查询之间成员关系变了"导致 platforms 与 platform_roles 对不上。
        Map<String, String> platformRoles = userService.platformRolesOf(user.id());
        Map<String, List<String>> platformRoleCodes = rbacService.roleCodesByPlatform(user.id());
        Map<String, List<String>> platformPermissions = rbacService.permissionCodesByPlatform(user.id());
        List<String> platforms = List.copyOf(platformRoles.keySet());
        TokenSubject subject = new TokenSubject(
                String.valueOf(user.id()), user.username(), user.displayName(),
                user.role(), platforms, platformRoles,
                platformRoleCodes, platformPermissions,
                user.permissionVersion(), authProvider);
        return new IssuedAccess(jwtService.issue(subject), keyStore.ttlSeconds(), platforms);
    }
}

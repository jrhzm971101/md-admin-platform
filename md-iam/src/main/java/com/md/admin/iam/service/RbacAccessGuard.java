package com.md.admin.iam.service;

import com.md.admin.common.core.api.ResultCode;
import com.md.admin.common.core.exception.BizException;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.stereotype.Component;

import java.util.Collection;
import java.util.List;
import java.util.Map;

/** RBAC 管理接口的动态平台权限校验。 */
@Component
public class RbacAccessGuard {

    public void requireUserRead(Jwt authentication) {
        if (!isSuperAdmin(authentication)
                && !hasPlatformPermission(authentication, "personnel", "user:read")) {
            throw forbidden();
        }
    }

    public void requireUserManage(Jwt authentication) {
        if (!isSuperAdmin(authentication)
                && !hasPlatformPermission(authentication, "personnel", "user:manage")) {
            throw forbidden();
        }
    }

    public void requireMembershipManage(Jwt authentication) {
        if (!isSuperAdmin(authentication)
                && !hasPlatformPermission(authentication, "personnel", "platform_member:manage")) {
            throw forbidden();
        }
    }

    public void requireUserAccessRead(Jwt authentication, String platform) {
        if (isSuperAdmin(authentication)
                || hasPlatformPermission(authentication, "personnel", "user:read")) {
            return;
        }
        requireRoleRead(authentication, platform);
    }

    public void requireRoleRead(Jwt authentication, String platform) {
        if (!isSuperAdmin(authentication)
                && !hasPlatformPermission(authentication, platform, "access:member:read")
                && !hasPlatformPermission(authentication, platform, "access:role:manage")) {
            throw forbidden();
        }
    }

    public void requireRoleManage(Jwt authentication, String platform) {
        if (!isSuperAdmin(authentication)
                && !hasPlatformPermission(authentication, platform, "access:role:manage")) {
            throw forbidden();
        }
    }

    public boolean isSuperAdmin(Jwt jwt) {
        return jwt != null && "SUPER_ADMIN".equals(jwt.getClaimAsString("role"));
    }

    private boolean hasPlatformPermission(
            Jwt jwt, String platform, String permission) {
        return java.util.Optional.ofNullable(jwt)
                .map(Jwt::getClaims)
                .map(claims -> claims.get("platform_permissions"))
                .filter(Map.class::isInstance)
                .map(Map.class::cast)
                .map(map -> map.get(platform))
                .map(RbacAccessGuard::strings)
                .map(values -> values.contains(permission))
                .orElse(false);
    }

    private static List<String> strings(Object value) {
        if (value instanceof Collection<?> collection) {
            return collection.stream().map(String::valueOf).toList();
        }
        return List.of();
    }

    private static BizException forbidden() {
        return new BizException(ResultCode.FORBIDDEN.code(), "缺少当前平台 RBAC 管理权限");
    }
}

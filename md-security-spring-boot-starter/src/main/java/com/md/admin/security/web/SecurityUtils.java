package com.md.admin.security.web;

import org.springframework.security.authentication.AnonymousAuthenticationToken;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContextHolder;

/** 便捷取当前登录信息。 */
public final class SecurityUtils {

    private SecurityUtils() {
    }

    public static Authentication authentication() {
        Authentication a = SecurityContextHolder.getContext().getAuthentication();
        if (a == null || a instanceof AnonymousAuthenticationToken) {
            return null;
        }
        return a;
    }

    /** 是否已认证。 */
    public static boolean isAuthenticated() {
        return authentication() != null;
    }

    /** 取当前 JWT subject（userId）。 */
    public static String currentUserId() {
        Authentication a = authentication();
        if (a == null) {
            return null;
        }
        Object p = a.getPrincipal();
        if (p instanceof org.springframework.security.oauth2.jwt.Jwt jwt) {
            return jwt.getSubject();
        }
        return null;
    }
}

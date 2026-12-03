package com.md.admin.security.webflux.authority;

import com.md.admin.security.webflux.config.MdWebFluxSecurityProperties;
import org.springframework.security.core.GrantedAuthority;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.oauth2.jwt.Jwt;

import java.lang.reflect.Array;
import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 把 md-iam 的全局角色、平台多角色与平台权限转换为 Spring Security authority。
 */
public final class PlatformAuthorityConverter {

    private PlatformAuthorityConverter() {
    }

    public static Collection<GrantedAuthority> convert(
            Jwt jwt,
            MdWebFluxSecurityProperties properties) {
        Map<String, GrantedAuthority> unique = new LinkedHashMap<>();
        addRole(unique, jwt.getClaimAsString(properties.roleClaim()), properties.rolePrefix());

        String platformCode = properties.platformCode();
        if (platformCode == null || platformCode.isBlank()) {
            return List.copyOf(unique.values());
        }

        addLegacyPlatformRole(unique, jwt, platformCode, properties);
        addPlatformRoles(unique, jwt, platformCode, properties);
        addPlatformPermissions(unique, jwt, platformCode, properties);
        return List.copyOf(unique.values());
    }

    private static void addLegacyPlatformRole(
            Map<String, GrantedAuthority> unique,
            Jwt jwt,
            String platformCode,
            MdWebFluxSecurityProperties properties) {
        Object role = platformValue(jwt, properties.platformRoleClaim(), platformCode);
        for (Object value : values(role)) {
            addRole(unique, value == null ? null : String.valueOf(value), properties.rolePrefix());
        }
    }

    private static void addPlatformRoles(
            Map<String, GrantedAuthority> unique,
            Jwt jwt,
            String platformCode,
            MdWebFluxSecurityProperties properties) {
        Object roles = platformValue(jwt, properties.platformRoleCodesClaim(), platformCode);
        for (Object value : values(roles)) {
            addRole(unique, value == null ? null : String.valueOf(value), properties.rolePrefix());
        }
    }

    private static void addPlatformPermissions(
            Map<String, GrantedAuthority> unique,
            Jwt jwt,
            String platformCode,
            MdWebFluxSecurityProperties properties) {
        Object permissions = platformValue(jwt, properties.platformPermissionClaim(), platformCode);
        for (Object value : values(permissions)) {
            if (value == null || String.valueOf(value).isBlank()) {
                continue;
            }
            String authority = String.valueOf(value).trim();
            unique.putIfAbsent(authority, new SimpleGrantedAuthority(authority));
        }
    }

    private static Object platformValue(Jwt jwt, String claimName, String platformCode) {
        Object claim = jwt.getClaims().get(claimName);
        return claim instanceof Map<?, ?> map ? map.get(platformCode) : null;
    }

    private static void addRole(
            Map<String, GrantedAuthority> unique,
            String role,
            String prefix) {
        if (role == null || role.isBlank()) {
            return;
        }
        String value = role.trim();
        String authority = value.startsWith(prefix) ? value : prefix + value;
        unique.putIfAbsent(authority, new SimpleGrantedAuthority(authority));
    }

    private static Collection<?> values(Object value) {
        if (value == null) {
            return List.of();
        }
        if (value instanceof Collection<?> collection) {
            return collection;
        }
        if (value.getClass().isArray()) {
            List<Object> result = new ArrayList<>();
            for (int i = 0; i < Array.getLength(value); i++) {
                result.add(Array.get(value, i));
            }
            return result;
        }
        return List.of(value);
    }
}

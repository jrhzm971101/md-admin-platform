package com.md.admin.security.webflux.web;

import org.springframework.security.oauth2.jwt.Jwt;

import java.lang.reflect.Array;
import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.Map;

/**
 * 当前登录用户视图。
 *
 * @param userId          JWT sub
 * @param username        preferred_username
 * @param displayName     display_name
 * @param role            全局角色
 * @param platformRole    当前平台的兼容主角色
 * @param platformRoles   当前平台的全量角色
 * @param permissions     当前平台的全量权限
 */
public record CurrentUserView(
        String userId,
        String username,
        String displayName,
        String role,
        String platformRole,
        List<String> platformRoles,
        List<String> permissions) {

    public static CurrentUserView from(
            Jwt jwt,
            String platformCode,
            String legacyRoleClaim,
            String roleCodesClaim,
            String permissionClaim) {
        String legacyRole = platformValue(jwt, legacyRoleClaim, platformCode);
        List<String> roles = stringValues(platformValue(jwt, roleCodesClaim, platformCode));
        if (roles.isEmpty() && legacyRole != null && !legacyRole.isBlank()) {
            roles = List.of(legacyRole);
        }
        return new CurrentUserView(
                jwt.getSubject(),
                jwt.getClaimAsString("preferred_username"),
                jwt.getClaimAsString("display_name"),
                jwt.getClaimAsString("role"),
                legacyRole,
                List.copyOf(roles),
                List.copyOf(stringValues(platformValue(jwt, permissionClaim, platformCode))));
    }

    private static String platformValue(Jwt jwt, String claimName, String platformCode) {
        Object value = jwt.getClaims().get(claimName);
        if (!(value instanceof Map<?, ?> map) || platformCode == null || platformCode.isBlank()) {
            return null;
        }
        Object role = map.get(platformCode);
        return role == null ? null : String.valueOf(role);
    }

    private static List<String> stringValues(Object value) {
        if (value == null) {
            return List.of();
        }
        Collection<?> values;
        if (value instanceof Collection<?> collection) {
            values = collection;
        } else if (value.getClass().isArray()) {
            List<Object> array = new ArrayList<>();
            for (int i = 0; i < Array.getLength(value); i++) {
                array.add(Array.get(value, i));
            }
            values = array;
        } else {
            values = List.of(value);
        }
        return values.stream()
                .filter(item -> item != null && !String.valueOf(item).isBlank())
                .map(item -> String.valueOf(item).trim())
                .distinct()
                .toList();
    }
}

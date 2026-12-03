package com.md.admin.iam.service;

import java.util.List;
import java.util.Map;

/** IAM RBAC 对外视图。 */
public final class RbacViews {

    private RbacViews() {
    }

    public record PermissionView(
            Long id,
            String platform,
            String code,
            String name,
            String type,
            Long parentId,
            int sort,
            boolean builtIn,
            int status) {
    }

    public record RoleView(
            Long id,
            String platform,
            String code,
            String name,
            String description,
            boolean builtIn,
            int status,
            List<PermissionView> permissions) {
    }

    public record MemberView(
            Long userId,
            String username,
            String displayName,
            String globalRole,
            int status,
            List<String> roleCodes,
            List<String> permissions) {
    }

    public record AccessView(
            Long userId,
            String username,
            String displayName,
            String globalRole,
            int status,
            List<String> platforms,
            Map<String, List<String>> platformRoles,
            Map<String, List<String>> platformPermissions) {
    }

    public record RoleUpsert(
            String platform,
            String code,
            String name,
            String description,
            List<Long> permissionIds,
            Boolean enabled) {
    }

    public record PermissionUpsert(
            String platform,
            String code,
            String name,
            String type,
            Long parentId,
            Integer sort,
            Boolean enabled) {
    }
}

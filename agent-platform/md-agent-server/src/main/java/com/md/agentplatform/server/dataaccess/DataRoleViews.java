package com.md.agentplatform.server.dataaccess;

import java.util.List;

/** Agent 本地数据角色接口模型。 */
public final class DataRoleViews {

    private DataRoleViews() {
    }

    public record ResourceRef(
            DataRoleResourceType resourceType,
            String resourceKey) {
    }

    public record RoleView(
            String roleKey,
            String displayName,
            String description,
            boolean enabled,
            List<ResourceRef> resources,
            List<Long> userIds,
            long createdAtMs,
            long updatedAtMs,
            String createdBy,
            String updatedBy) {
    }

    public record RoleUpsert(
            String roleKey,
            String displayName,
            String description,
            Boolean enabled,
            List<ResourceRef> resources,
            List<Long> userIds) {
    }

    public record ResourceOption(
            DataRoleResourceType resourceType,
            String resourceKey,
            String displayName,
            String description,
            String status,
            String ownerId,
            boolean defaultVisible,
            String source) {
    }
}

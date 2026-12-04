package com.md.agentplatform.model.dataaccess.request;

import com.md.agentplatform.model.dataaccess.response.DataRoleViews;

import java.util.List;

/** 数据角色新增/更新请求。 */
public record DataRoleUpsertRequest(
        String roleKey,
        String displayName,
        String description,
        Boolean enabled,
        List<DataRoleViews.ResourceRef> resources,
        List<Long> userIds) {
}

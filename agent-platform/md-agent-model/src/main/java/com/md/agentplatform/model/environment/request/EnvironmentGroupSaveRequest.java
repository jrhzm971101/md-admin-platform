package com.md.agentplatform.model.environment.request;

import com.md.agentplatform.model.environment.response.EnvironmentViews;

import java.util.List;

/** 新建/保存环境分组请求。 */
public record EnvironmentGroupSaveRequest(
        String groupCode,
        String displayName,
        String icon,
        String description,
        Integer sortOrder,
        List<EnvironmentViews.KeyTemplate> keys) {
}

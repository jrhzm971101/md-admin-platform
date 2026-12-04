package com.md.agentplatform.model.toolgroup.request;

import java.util.List;

/** 工具组新增/更新请求。 */
public record ToolGroupUpsertRequest(
        String groupKey,
        String displayName,
        String description,
        String skillName,
        Boolean enabled,
        List<String> toolBeanNames) {
}

package com.md.agentplatform.model.environment.request;

import java.util.List;
import java.util.Map;

/** 新建/保存环境请求。 */
public record EnvironmentSaveRequest(
        String envCode,
        String displayName,
        String description,
        Boolean enabled,
        Integer sortOrder,
        Map<String, List<String>> bindings) {
}

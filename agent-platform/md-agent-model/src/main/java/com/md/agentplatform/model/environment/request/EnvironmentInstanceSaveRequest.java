package com.md.agentplatform.model.environment.request;

import java.util.Map;

/** 新建/保存环境实例请求。 */
public record EnvironmentInstanceSaveRequest(
        String displayName,
        Boolean enabled,
        Integer sortOrder,
        Map<String, String> values) {
}

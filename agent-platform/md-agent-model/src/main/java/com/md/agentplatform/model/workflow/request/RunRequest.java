package com.md.agentplatform.model.workflow.request;

import java.util.Map;

/** 工作流运行请求。 */
public record RunRequest(
        Map<String, Object> input,
        String userId,
        String triggerRef) {
}

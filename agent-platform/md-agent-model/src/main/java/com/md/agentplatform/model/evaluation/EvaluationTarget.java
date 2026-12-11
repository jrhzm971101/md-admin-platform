package com.md.agentplatform.model.evaluation;

import java.util.LinkedHashMap;
import java.util.Map;

/** 规范化后的评测目标。 */
public record EvaluationTarget(
        EvaluationTargetType type,
        String agentId,
        String modelRef,
        String workflowKey,
        String mode,
        Integer limit,
        Boolean waitForSubagents,
        Integer subagentWaitMs) {

    public Map<String, Object> asMap() {
        LinkedHashMap<String, Object> value = new LinkedHashMap<>();
        value.put("type", type.name());
        if (agentId != null) {
            value.put("agentId", agentId);
        }
        if (modelRef != null) {
            value.put("modelRef", modelRef);
        }
        if (workflowKey != null) {
            value.put("workflowKey", workflowKey);
        }
        if (mode != null) {
            value.put("mode", mode);
        }
        if (limit != null) {
            value.put("limit", limit);
        }
        if (waitForSubagents != null) {
            value.put("waitForSubagents", waitForSubagents);
        }
        if (subagentWaitMs != null) {
            value.put("subagentWaitMs", subagentWaitMs);
        }
        return value;
    }
}

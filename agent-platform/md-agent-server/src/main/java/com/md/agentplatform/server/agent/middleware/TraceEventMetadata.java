package com.md.agentplatform.server.agent.middleware;

import java.util.LinkedHashMap;
import java.util.Map;

/** 事件结构上下文构造器，避免各采集器对 key 名各自拼字符串。 */
final class TraceEventMetadata {

    private TraceEventMetadata() {
    }

    static Map<String, Object> stage(
            String agentName,
            String agentSessionId,
            String toolCallId,
            String actionSummary,
            boolean key) {
        return build(agentName, agentSessionId, toolCallId, actionSummary, key, null, null);
    }

    static Map<String, Object> framework(
            String agentName,
            String agentSessionId,
            String frameworkEventType,
            String source,
            String toolCallId,
            String actionSummary) {
        return build(agentName, agentSessionId, toolCallId, actionSummary, true,
                frameworkEventType, source);
    }

    private static Map<String, Object> build(
            String agentName,
            String agentSessionId,
            String toolCallId,
            String actionSummary,
            boolean key,
            String frameworkEventType,
            String source) {
        Map<String, Object> metadata = new LinkedHashMap<>();
        put(metadata, "agentName", agentName);
        put(metadata, "agentSessionId", agentSessionId);
        put(metadata, "toolCallId", toolCallId);
        put(metadata, "actionSummary", actionSummary);
        metadata.put("key", key);
        put(metadata, "frameworkEventType", frameworkEventType);
        put(metadata, "source", source);
        return metadata;
    }

    static Map<String, Object> copyWithKey(Map<String, Object> metadata, boolean key) {
        Map<String, Object> copy = metadata == null
                ? new LinkedHashMap<>() : new LinkedHashMap<>(metadata);
        copy.put("key", key);
        return copy;
    }

    private static void put(Map<String, Object> target, String key, String value) {
        if (value != null && !value.isBlank()) {
            target.put(key, value);
        }
    }
}

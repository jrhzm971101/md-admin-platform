package com.md.agentplatform.server.agent.middleware;

import io.agentscope.core.agent.RuntimeContext;

import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * 同一次推理里，上下文守卫与调用链观测之间的轻量交接点。
 *
 * <p>只挂在 RuntimeContext 上，不进入全局状态；同名 Agent 的多轮推理串行执行，
 * 子 Agent 用各自的 agentName 分桶，不会把父子指标串到一起。
 */
final class ContextTelemetry {

    private static final String KEY = "md.context.telemetry";

    private ContextTelemetry() {
    }

    static void clear(RuntimeContext ctx, String agentName) {
        if (ctx == null || agentName == null) {
            return;
        }
        bucket(ctx).remove(agentName);
    }

    static void publish(RuntimeContext ctx, String agentName, Map<String, Object> metrics) {
        if (ctx == null || agentName == null || metrics == null) {
            return;
        }
        bucket(ctx).put(agentName, Map.copyOf(metrics));
    }

    static Map<String, Object> read(RuntimeContext ctx, String agentName) {
        if (ctx == null || agentName == null) {
            return Map.of();
        }
        return bucket(ctx).getOrDefault(agentName, Map.of());
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Map<String, Object>> bucket(RuntimeContext ctx) {
        Object existing = ctx.get(KEY);
        if (existing instanceof Map<?, ?> map) {
            return (Map<String, Map<String, Object>>) map;
        }
        Map<String, Map<String, Object>> created = new ConcurrentHashMap<>();
        ctx.put(KEY, created);
        return created;
    }
}

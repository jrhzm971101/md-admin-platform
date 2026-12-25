package com.md.agentplatform.server.agent;

import io.agentscope.harness.agent.memory.MemoryConfig;
import io.agentscope.harness.agent.memory.compaction.CompactionConfig;

import java.time.Duration;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/** 将数据库中的 JSON 配置转换成 Harness 框架配置对象。 */
final class HarnessConfigFactory {

    private HarnessConfigFactory() {
    }

    static CompactionConfig.TruncateArgsConfig truncateArgs(Map<String, Object> raw) {
        if (raw == null || raw.isEmpty()) return null;
        CompactionConfig.TruncateArgsConfig.TruncateArgsBuilder cfg =
                CompactionConfig.TruncateArgsConfig.builder();
        Integer value;
        if ((value = intOf(raw, "triggerMessages")) != null) cfg.triggerMessages(value);
        if ((value = intOf(raw, "triggerTokens")) != null) cfg.triggerTokens(value);
        if ((value = intOf(raw, "keepMessages")) != null) cfg.keepMessages(value);
        if ((value = intOf(raw, "keepTokens")) != null) cfg.keepTokens(value);
        if ((value = intOf(raw, "maxArgLength")) != null) cfg.maxArgLength(value);
        if (raw.get("truncationText") instanceof String text && !text.isBlank()) {
            cfg.truncationText(text);
        }
        return cfg.build();
    }

    static CompactionConfig.PruneConfig prune(Map<String, Object> raw) {
        if (raw == null || raw.isEmpty()) return null;
        CompactionConfig.PruneConfig.PruneBuilder cfg = CompactionConfig.PruneConfig.builder();
        Integer value;
        if ((value = intOf(raw, "protectTokens")) != null) cfg.protectTokens(value);
        if ((value = intOf(raw, "minimumTokens")) != null) cfg.minimumTokens(value);
        if ((value = intOf(raw, "maxOutputChars")) != null) cfg.maxOutputChars(value);
        if (raw.get("excludedTools") instanceof List<?> list) {
            Set<String> names = new LinkedHashSet<>();
            for (Object item : list) if (item != null) names.add(String.valueOf(item));
            cfg.excludedTools(names);
        }
        return cfg.build();
    }

    static MemoryConfig.FlushTrigger flushTrigger(
            ContextPolicyResolver.MemoryFlush flush) {
        if (flush == null) return null;
        return switch (flush.mode()) {
            case ALWAYS -> MemoryConfig.FlushTrigger.always();
            case NEVER -> MemoryConfig.FlushTrigger.never();
            case THROTTLED -> MemoryConfig.FlushTrigger.throttled(
                    Duration.ofMillis(flush.intervalMs()));
        };
    }

    private static Integer intOf(Map<String, Object> raw, String key) {
        Object value = raw.get(key);
        return value instanceof Number number ? number.intValue() : null;
    }
}

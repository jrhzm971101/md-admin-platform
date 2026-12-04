package com.md.agentplatform.server.agent;

import com.md.agentplatform.model.agent.model.AgentDefinition;
import com.md.agentplatform.model.agent.model.ContextPolicyMode;
import com.md.agentplatform.model.agent.model.MemoryFlushMode;

import java.time.Duration;
import java.util.Map;
import java.util.Objects;

/**
 * 把 AgentDefinition 上分散的上下文字段解析成一份最终生效策略。
 *
 * <p>本类只做确定性的字段合并，不装配框架对象、不发起模型调用：
 * <ul>
 *   <li>REACT 是否挂轻量守卫；</li>
 *   <li>压缩 / 记忆 / 工具结果驱逐是否配置；</li>
 *   <li>压缩模型和记忆模型如何回退到辅助模型；</li>
 *   <li>简化 Flush 字段如何映射，以及显式 flushTrigger 的优先级。</li>
 * </ul>
 *
 * <p>第 4 步的 HARNESS `OFF / DEFAULT / CUSTOM` 装配语义也应收口在这里，
 * 避免 Builder 再长出一套独立判断。
 */
public final class ContextPolicyResolver {

    public static final long DEFAULT_MEMORY_FLUSH_INTERVAL_MS = Duration.ofMinutes(10).toMillis();

    private ContextPolicyResolver() {
    }

    public static EffectiveContextPolicy resolve(AgentDefinition def) {
        Objects.requireNonNull(def, "def");
        return new EffectiveContextPolicy(
                guardEnabled(def),
                positiveOrNull(def.getMaxContextTokens()),
                Boolean.TRUE.equals(def.getCompactionDisabled()),
                hasCompactionConfig(def),
                hasMemoryConfig(def),
                resolveMemoryFlush(def),
                Boolean.TRUE.equals(def.getEvictDisabled()),
                hasEvictConfig(def),
                firstNonBlank(def.getCompactionModelRef(), def.getAuxiliaryModelRef()),
                firstNonBlank(def.getMemoryModelRef(), def.getAuxiliaryModelRef()));
    }

    private static boolean guardEnabled(AgentDefinition def) {
        return def.getType() == AgentDefinition.Type.REACT
                && def.getContextPolicyMode() != ContextPolicyMode.OFF;
    }

    /**
     * 显式 flush_trigger 使用原来的完全优先级；否则读取简化字段。
     *
     * <p>这里不替 HARNESS 凭空设置默认 trigger。只有数据库里存在 Memory 行，
     * 迁移后的 memory_flush_mode=THROTTLED 才会进入这里；没有 Memory 行仍保持
     * 「不向框架传 MemoryConfig」的原有边界。第 4 步再决定 HARNESS 的完整默认策略。
     */
    static MemoryFlush resolveMemoryFlush(AgentDefinition def) {
        MemoryFlush explicit = fromExplicitTrigger(def.getFlushTrigger());
        if (explicit != null) {
            return explicit;
        }

        MemoryFlushMode mode = def.getMemoryFlushMode();
        if (mode == null) {
            return null;
        }
        return switch (mode) {
            case ALWAYS -> new MemoryFlush(MemoryFlush.Mode.ALWAYS, 0L);
            case COMPACTION_ONLY -> new MemoryFlush(MemoryFlush.Mode.NEVER, 0L);
            case THROTTLED -> {
                Long configured = def.getMemoryFlushIntervalMs();
                long interval = configured == null || configured <= 0
                        ? DEFAULT_MEMORY_FLUSH_INTERVAL_MS
                        : configured;
                yield new MemoryFlush(MemoryFlush.Mode.THROTTLED, interval);
            }
        };
    }

    private static MemoryFlush fromExplicitTrigger(Map<String, Object> raw) {
        if (raw == null || raw.isEmpty()) {
            return null;
        }
        Object modeValue = raw.get("mode");
        String mode = modeValue == null ? "" : String.valueOf(modeValue).trim().toUpperCase();
        return switch (mode) {
            case "ALWAYS" -> new MemoryFlush(MemoryFlush.Mode.ALWAYS, 0L);
            case "NEVER" -> new MemoryFlush(MemoryFlush.Mode.NEVER, 0L);
            case "THROTTLED" -> new MemoryFlush(
                    MemoryFlush.Mode.THROTTLED,
                    nonNegativeLong(raw.get("minGapMs")));
            default -> null;
        };
    }

    private static long nonNegativeLong(Object value) {
        if (!(value instanceof Number number)) {
            return 0L;
        }
        return Math.max(0L, number.longValue());
    }

    private static Integer positiveOrNull(Integer value) {
        return value != null && value > 0 ? value : null;
    }

    private static boolean hasCompactionConfig(AgentDefinition def) {
        return def.getTriggerMessages() != null || def.getTriggerTokens() != null
                || def.getReserved() != null || def.getKeepMessages() != null
                || def.getKeepTokens() != null || def.getKeepTokensMin() != null
                || def.getKeepTokensMax() != null || def.getKeepTokensRatio() != null
                || notBlank(def.getSummaryPrompt()) || def.getFlushBeforeCompact() != null
                || def.getOffloadBeforeCompact() != null || notBlank(def.getCompactionModelRef())
                || notBlank(def.getAuxiliaryModelRef())
                || (def.getTruncateArgs() != null && !def.getTruncateArgs().isEmpty())
                || (def.getPrune() != null && !def.getPrune().isEmpty());
    }

    private static boolean hasMemoryConfig(AgentDefinition def) {
        return notBlank(def.getMemoryModelRef()) || notBlank(def.getFlushPrompt())
                || notBlank(def.getAuxiliaryModelRef())
                || notBlank(def.getConsolidationPrompt()) || def.getConsolidationMaxTokens() != null
                || def.getConsolidationMinGapMs() != null || def.getDailyFileRetentionDays() != null
                || def.getSessionRetentionDays() != null
                || (def.getFlushTrigger() != null && !def.getFlushTrigger().isEmpty())
                || def.getMemoryFlushMode() != null || def.getMemoryFlushIntervalMs() != null;
    }

    private static boolean hasEvictConfig(AgentDefinition def) {
        return def.getEvictMaxResultChars() != null || def.getEvictPreviewChars() != null
                || notBlank(def.getEvictPath()) || !def.getEvictExcludedTools().isEmpty();
    }

    private static String firstNonBlank(String first, String fallback) {
        return first != null && !first.isBlank() ? first : fallback;
    }

    private static boolean notBlank(String value) {
        return value != null && !value.isBlank();
    }

    /** Builder 的唯一上下文装配输入。 */
    public record EffectiveContextPolicy(
            boolean reactGuardEnabled,
            Integer maxContextTokens,
            boolean compactionDisabled,
            boolean compactionConfigured,
            boolean memoryConfigured,
            MemoryFlush memoryFlush,
            boolean evictionDisabled,
            boolean evictionConfigured,
            String compactionModelRef,
            String memoryModelRef) {
    }

    /**
     * 与框架解耦的 Flush 描述。Builder 再把它翻译成 MemoryConfig.FlushTrigger。
     */
    public record MemoryFlush(Mode mode, long intervalMs) {

        public enum Mode {
            ALWAYS,
            NEVER,
            THROTTLED
        }
    }
}

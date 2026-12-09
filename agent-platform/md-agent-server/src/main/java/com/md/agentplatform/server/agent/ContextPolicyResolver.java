package com.md.agentplatform.server.agent;

import com.md.agentplatform.model.agent.model.AgentDefinition;
import com.md.agentplatform.model.agent.model.ContextPolicyMode;
import com.md.agentplatform.model.agent.model.MemoryFlushMode;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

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

    private static final Logger log = LoggerFactory.getLogger(ContextPolicyResolver.class);

    private ContextPolicyResolver() {
    }

    public static EffectiveContextPolicy resolve(
            AgentDefinition def, long defaultMemoryFlushIntervalMs) {
        Objects.requireNonNull(def, "def");
        ContextPolicyMode policyMode = effectiveMode(def);
        boolean custom = policyMode == ContextPolicyMode.CUSTOM;
        boolean defaultHarness = def.getType() == AgentDefinition.Type.HARNESS
                && policyMode == ContextPolicyMode.DEFAULT;
        MemoryFlush memoryFlush = resolveMemoryFlush(
                def, policyMode, defaultMemoryFlushIntervalMs);
        return new EffectiveContextPolicy(
                policyMode,
                policyMode != ContextPolicyMode.OFF && def.getType() == AgentDefinition.Type.REACT,
                custom ? positiveOrNull(def.getMaxContextTokens()) : null,
                custom && Boolean.TRUE.equals(def.getCompactionDisabled()),
                custom && hasCompactionConfig(def),
                custom ? hasMemoryConfig(def) || memoryFlush != null : defaultHarness,
                memoryFlush,
                custom && Boolean.TRUE.equals(def.getEvictDisabled()),
                custom && hasEvictConfig(def),
                custom ? firstNonBlank(def.getCompactionModelRef(), def.getAuxiliaryModelRef()) : null,
                custom ? firstNonBlank(def.getMemoryModelRef(), def.getAuxiliaryModelRef()) : null);
    }

    /**
     * HARNESS 的上下文安全能力不能被配置为完全关闭。存量快照里如果出现 OFF，
     * 装配时安全回落为 DEFAULT；保存入口会由控制面校验直接拒绝。
     */
    private static ContextPolicyMode effectiveMode(AgentDefinition def) {
        ContextPolicyMode mode = def.getContextPolicyMode() == null
                ? ContextPolicyMode.DEFAULT
                : def.getContextPolicyMode();
        if (def.getType() == AgentDefinition.Type.HARNESS && mode == ContextPolicyMode.OFF) {
            log.warn("[Agent] {} 是 HARNESS，contextPolicyMode=OFF 不安全，装配时按 DEFAULT 处理",
                    def.getName());
            return ContextPolicyMode.DEFAULT;
        }
        return mode;
    }

    /**
     * 显式 flush_trigger 使用原来的完全优先级；否则读取简化字段。
     *
     * <p>HARNESS DEFAULT 在没有任何显式配置时注入 10 分钟节流；CUSTOM 保持框架默认。
     * 旧版 flush_trigger 仍然优先，保证存量 Agent 行为不被简化字段覆盖。
     */
    static MemoryFlush resolveMemoryFlush(
            AgentDefinition def, long defaultMemoryFlushIntervalMs) {
        return resolveMemoryFlush(
                def, effectiveMode(def), defaultMemoryFlushIntervalMs);
    }

    private static MemoryFlush resolveMemoryFlush(
            AgentDefinition def,
            ContextPolicyMode policyMode,
            long defaultMemoryFlushIntervalMs) {
        long fallbackInterval = Math.max(1L, defaultMemoryFlushIntervalMs);
        if (def.getType() == AgentDefinition.Type.HARNESS
                && policyMode == ContextPolicyMode.DEFAULT) {
            return new MemoryFlush(
                    MemoryFlush.Mode.THROTTLED,
                    fallbackInterval);
        }
        if (policyMode != ContextPolicyMode.CUSTOM) {
            return null;
        }

        MemoryFlush explicit = fromExplicitTrigger(def.getFlushTrigger());
        if (explicit != null) {
            return explicit;
        }

        MemoryFlushMode flushMode = def.getMemoryFlushMode();
        if (flushMode == null) {
            return null;
        }
        return switch (flushMode) {
            case ALWAYS -> new MemoryFlush(MemoryFlush.Mode.ALWAYS, 0L);
            case COMPACTION_ONLY -> new MemoryFlush(MemoryFlush.Mode.NEVER, 0L);
            case THROTTLED -> {
                Long configured = def.getMemoryFlushIntervalMs();
                long interval = configured == null || configured <= 0
                        ? fallbackInterval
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
            ContextPolicyMode contextPolicyMode,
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

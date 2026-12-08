package com.md.agentplatform.server.agent;

import com.md.agentplatform.model.agent.model.AgentDefinition;
import com.md.agentplatform.model.agent.model.ContextPolicyMode;
import com.md.agentplatform.model.agent.model.MemoryFlushMode;
import org.junit.jupiter.api.Test;

import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** 上下文默认值、模型回退和 Flush 优先级的统一解析。 */
class ContextPolicyResolverTest {

    @Test
    void reactGuardFollowsModeAndDropsNonPositiveBudget() {
        AgentDefinition react = react(ContextPolicyMode.DEFAULT, 32_000);
        ContextPolicyResolver.EffectiveContextPolicy policy = ContextPolicyResolver.resolve(react);
        assertEquals(ContextPolicyMode.DEFAULT, policy.contextPolicyMode());
        assertTrue(policy.reactGuardEnabled());
        assertNull(ContextPolicyResolver.resolve(react).maxContextTokens(),
                "平台默认模式不能沿用库里残留的自定义预算");

        react.setContextPolicyMode(ContextPolicyMode.OFF);
        policy = ContextPolicyResolver.resolve(react);
        assertEquals(ContextPolicyMode.OFF, policy.contextPolicyMode());
        assertFalse(policy.reactGuardEnabled());

        react.setContextPolicyMode(ContextPolicyMode.CUSTOM);
        react.setMaxContextTokens(32_000);
        assertEquals(32_000, ContextPolicyResolver.resolve(react).maxContextTokens());

        react.setMaxContextTokens(0);
        assertTrue(ContextPolicyResolver.resolve(react).reactGuardEnabled());
        assertNull(ContextPolicyResolver.resolve(react).maxContextTokens(),
                "非法历史值不进入中间件，回落为模型窗口默认预算");
    }

    @Test
    void harnessNeverAttachesReactGuard() {
        AgentDefinition harness = new AgentDefinition();
        harness.setType(AgentDefinition.Type.HARNESS);
        harness.setContextPolicyMode(ContextPolicyMode.DEFAULT);

        ContextPolicyResolver.EffectiveContextPolicy policy = ContextPolicyResolver.resolve(harness);
        assertEquals(ContextPolicyMode.DEFAULT, policy.contextPolicyMode());
        assertFalse(policy.reactGuardEnabled());
        assertTrue(policy.memoryConfigured());
        assertEquals(
                ContextPolicyResolver.MemoryFlush.Mode.THROTTLED,
                policy.memoryFlush().mode());
        assertEquals(
                ContextPolicyResolver.DEFAULT_MEMORY_FLUSH_INTERVAL_MS,
                policy.memoryFlush().intervalMs());
    }

    @Test
    void harnessOffFallsBackToDefaultSafely() {
        AgentDefinition harness = new AgentDefinition();
        harness.setName("legacy-harness-off");
        harness.setType(AgentDefinition.Type.HARNESS);
        harness.setContextPolicyMode(ContextPolicyMode.OFF);

        ContextPolicyResolver.EffectiveContextPolicy policy = ContextPolicyResolver.resolve(harness);
        assertEquals(ContextPolicyMode.DEFAULT, policy.contextPolicyMode());
        assertTrue(policy.memoryConfigured());
    }

    @Test
    void customHarnessWithoutFlushConfigKeepsFrameworkDefault() {
        AgentDefinition harness = new AgentDefinition();
        harness.setType(AgentDefinition.Type.HARNESS);
        harness.setContextPolicyMode(ContextPolicyMode.CUSTOM);

        ContextPolicyResolver.EffectiveContextPolicy policy = ContextPolicyResolver.resolve(harness);
        assertFalse(policy.memoryConfigured());
        assertNull(policy.memoryFlush());
    }

    @Test
    void auxiliaryModelIsTheFinalFallbackOnly() {
        AgentDefinition definition = new AgentDefinition();
        definition.setType(AgentDefinition.Type.HARNESS);
        definition.setContextPolicyMode(ContextPolicyMode.CUSTOM);
        definition.setAuxiliaryModelRef("aux-model");

        ContextPolicyResolver.EffectiveContextPolicy policy = ContextPolicyResolver.resolve(definition);
        assertEquals("aux-model", policy.compactionModelRef());
        assertEquals("aux-model", policy.memoryModelRef());
        assertTrue(policy.compactionConfigured(),
                "只配置辅助模型时也要生成压缩配置，否则该模型不会被使用");
        assertTrue(policy.memoryConfigured());

        definition.setCompactionModelRef("compact-model");
        definition.setMemoryModelRef("memory-model");
        policy = ContextPolicyResolver.resolve(definition);
        assertEquals("compact-model", policy.compactionModelRef());
        assertEquals("memory-model", policy.memoryModelRef());
    }

    @Test
    void simplifiedFlushModesMapToPolicyValues() {
        assertFlush(MemoryFlushMode.ALWAYS, null, ContextPolicyResolver.MemoryFlush.Mode.ALWAYS, 0L);
        assertFlush(
                MemoryFlushMode.THROTTLED,
                null,
                ContextPolicyResolver.MemoryFlush.Mode.THROTTLED,
                ContextPolicyResolver.DEFAULT_MEMORY_FLUSH_INTERVAL_MS);
        assertFlush(
                MemoryFlushMode.THROTTLED,
                120_000L,
                ContextPolicyResolver.MemoryFlush.Mode.THROTTLED,
                120_000L);
        assertFlush(
                MemoryFlushMode.COMPACTION_ONLY,
                null,
                ContextPolicyResolver.MemoryFlush.Mode.NEVER,
                0L);
    }

    @Test
    void explicitFlushTriggerWinsOverSimplifiedMode() {
        AgentDefinition definition = new AgentDefinition();
        definition.setType(AgentDefinition.Type.HARNESS);
        definition.setContextPolicyMode(ContextPolicyMode.CUSTOM);
        definition.setMemoryFlushMode(MemoryFlushMode.ALWAYS);
        definition.setFlushTrigger(Map.of("mode", "NEVER"));

        ContextPolicyResolver.MemoryFlush flush = ContextPolicyResolver.resolveMemoryFlush(definition);
        assertEquals(ContextPolicyResolver.MemoryFlush.Mode.NEVER, flush.mode());
    }

    @Test
    void defaultHarnessAppliesPlatformMemoryDefault() {
        AgentDefinition definition = new AgentDefinition();
        definition.setType(AgentDefinition.Type.HARNESS);

        ContextPolicyResolver.EffectiveContextPolicy policy = ContextPolicyResolver.resolve(definition);
        assertTrue(policy.memoryConfigured());
        assertEquals(ContextPolicyResolver.MemoryFlush.Mode.THROTTLED, policy.memoryFlush().mode());
    }

    @Test
    void defaultHarnessIgnoresStoredCustomContextAndMemoryValues() {
        AgentDefinition definition = new AgentDefinition();
        definition.setType(AgentDefinition.Type.HARNESS);
        definition.setContextPolicyMode(ContextPolicyMode.DEFAULT);
        definition.setMaxContextTokens(64_000);
        definition.setAuxiliaryModelRef("stored-aux-model");
        definition.setCompactionDisabled(true);
        definition.setTriggerTokens(12_000);
        definition.setMemoryFlushMode(MemoryFlushMode.ALWAYS);
        definition.setEvictDisabled(true);
        definition.setEvictMaxResultChars(50_000);

        ContextPolicyResolver.EffectiveContextPolicy policy = ContextPolicyResolver.resolve(definition);
        assertNull(policy.maxContextTokens());
        assertFalse(policy.compactionDisabled());
        assertFalse(policy.compactionConfigured());
        assertFalse(policy.evictionDisabled());
        assertFalse(policy.evictionConfigured());
        assertNull(policy.compactionModelRef());
        assertNull(policy.memoryModelRef());
        assertEquals(ContextPolicyResolver.MemoryFlush.Mode.THROTTLED, policy.memoryFlush().mode());
        assertEquals(
                ContextPolicyResolver.DEFAULT_MEMORY_FLUSH_INTERVAL_MS,
                policy.memoryFlush().intervalMs());
    }

    @Test
    void disabledFlagsWinOverConfiguredValues() {
        AgentDefinition definition = new AgentDefinition();
        definition.setType(AgentDefinition.Type.HARNESS);
        definition.setContextPolicyMode(ContextPolicyMode.CUSTOM);
        definition.setCompactionDisabled(true);
        definition.setTriggerTokens(10_000);
        definition.setEvictDisabled(true);
        definition.setEvictMaxResultChars(50_000);

        ContextPolicyResolver.EffectiveContextPolicy policy = ContextPolicyResolver.resolve(definition);
        assertTrue(policy.compactionDisabled());
        assertTrue(policy.evictionDisabled());
        assertTrue(policy.compactionConfigured());
        assertTrue(policy.evictionConfigured());
    }

    private static AgentDefinition react(ContextPolicyMode mode, Integer maxContextTokens) {
        AgentDefinition definition = new AgentDefinition();
        definition.setType(AgentDefinition.Type.REACT);
        definition.setContextPolicyMode(mode);
        definition.setMaxContextTokens(maxContextTokens);
        return definition;
    }

    private static void assertFlush(
            MemoryFlushMode mode,
            Long intervalMs,
            ContextPolicyResolver.MemoryFlush.Mode expectedMode,
            long expectedIntervalMs) {
        AgentDefinition definition = new AgentDefinition();
        definition.setType(AgentDefinition.Type.HARNESS);
        definition.setContextPolicyMode(ContextPolicyMode.CUSTOM);
        definition.setMemoryFlushMode(mode);
        definition.setMemoryFlushIntervalMs(intervalMs);

        ContextPolicyResolver.MemoryFlush flush = ContextPolicyResolver.resolveMemoryFlush(definition);
        assertEquals(expectedMode, flush.mode());
        assertEquals(expectedIntervalMs, flush.intervalMs());
    }
}

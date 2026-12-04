package com.md.agentplatform.server.agent;

import com.md.agentplatform.model.agent.model.AgentDefinition;
import com.md.agentplatform.model.agent.model.MemoryFlushMode;
import io.agentscope.harness.agent.memory.MemoryConfig;
import org.junit.jupiter.api.Test;

import java.time.Duration;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

/** 简化 Flush 字段到框架 FlushTrigger 的映射，以及显式高级配置的覆盖规则。 */
class ConfigurableAgentBuilderMemoryConfigTest {

    @Test
    void mapsSimplifiedFlushModes() {
        assertEquals(
                MemoryConfig.FlushTrigger.always(),
                trigger(MemoryFlushMode.ALWAYS, null));
        assertEquals(
                MemoryConfig.FlushTrigger.throttled(Duration.ofMinutes(10)),
                trigger(MemoryFlushMode.THROTTLED, null));
        assertEquals(
                MemoryConfig.FlushTrigger.throttled(Duration.ofMinutes(2)),
                trigger(MemoryFlushMode.THROTTLED, Duration.ofMinutes(2).toMillis()));
        assertEquals(
                MemoryConfig.FlushTrigger.never(),
                trigger(MemoryFlushMode.COMPACTION_ONLY, null));
    }

    @Test
    void explicitFlushTriggerWinsOverSimplifiedMode() {
        AgentDefinition definition = new AgentDefinition();
        definition.setMemoryFlushMode(MemoryFlushMode.ALWAYS);
        definition.setFlushTrigger(Map.of("mode", "NEVER"));

        assertEquals(
                MemoryConfig.FlushTrigger.never(),
                ConfigurableAgentBuilder.effectiveFlushTrigger(definition));
    }

    @Test
    void noSimplifiedOrExplicitModeKeepsFrameworkDefault() {
        assertNull(ConfigurableAgentBuilder.effectiveFlushTrigger(new AgentDefinition()));
    }

    private static MemoryConfig.FlushTrigger trigger(MemoryFlushMode mode, Long intervalMs) {
        AgentDefinition definition = new AgentDefinition();
        definition.setMemoryFlushMode(mode);
        definition.setMemoryFlushIntervalMs(intervalMs);
        return ConfigurableAgentBuilder.effectiveFlushTrigger(definition);
    }
}

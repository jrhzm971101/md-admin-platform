package com.md.agentplatform.server.agent;

import com.md.agentplatform.model.agent.entity.AgentEntity;
import com.md.agentplatform.model.agent.entity.AgentMemoryEntity;
import com.md.agentplatform.model.agent.entity.AgentRuntimeEntity;
import com.md.agentplatform.model.agent.model.AgentDefinition;
import com.md.agentplatform.model.agent.model.AgentDefinitionBundle;
import com.md.agentplatform.model.agent.model.ContextPolicyMode;
import com.md.agentplatform.model.agent.model.MemoryFlushMode;
import com.md.agentplatform.server.toolgroup.ToolGroupAdminService;
import com.md.agentplatform.server.toolgroup.ToolGroupRuntimeConfig;
import org.junit.jupiter.api.Test;
import org.springframework.test.util.ReflectionTestUtils;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/** 上下文策略与简化记忆字段在行束 → AgentDefinition 转换中的映射和优先级。 */
class AgentDefinitionResolverContextConfigTest {

    @Test
    void mapsDefaultsAndFallsBackToAuxiliaryModel() {
        AgentDefinition definition = resolve(runtime(null, "aux-model"), memory(null, null, null, null));

        assertEquals(ContextPolicyMode.DEFAULT, definition.getContextPolicyMode(),
                "存量行没有 context_policy_mode 时应按 DEFAULT 处理");
        assertEquals("aux-model", definition.getAuxiliaryModelRef());
        assertNull(definition.getCompactionModelRef(),
                "功能专属模型为空时保持空值，由 ContextPolicyResolver 统一回退");
        assertNull(definition.getMemoryModelRef());
    }

    @Test
    void explicitFeatureModelsWinOverAuxiliaryModel() {
        AgentDefinition definition = resolve(
                runtime("CUSTOM", "aux-model"),
                memory("compact-model", "memory-model", "THROTTLED", 120_000L));

        assertEquals(ContextPolicyMode.CUSTOM, definition.getContextPolicyMode());
        assertEquals("compact-model", definition.getCompactionModelRef());
        assertEquals("memory-model", definition.getMemoryModelRef());
        assertEquals(MemoryFlushMode.THROTTLED, definition.getMemoryFlushMode());
        assertEquals(120_000L, definition.getMemoryFlushIntervalMs());
    }

    private static AgentDefinition resolve(AgentRuntimeEntity runtime, AgentMemoryEntity memory) {
        AgentDefinitionResolver resolver = new AgentDefinitionResolver();
        ToolGroupAdminService toolGroups = mock(ToolGroupAdminService.class);
        when(toolGroups.runtimeConfig(anyString(), any()))
                .thenReturn(ToolGroupRuntimeConfig.empty());
        ReflectionTestUtils.setField(resolver, "toolGroupService", toolGroups);

        AgentEntity agent = new AgentEntity();
        agent.setAgentName("context-config-test");
        agent.setAgentType("HARNESS");
        agent.setEnabled(Boolean.TRUE);

        AgentDefinitionBundle bundle = new AgentDefinitionBundle();
        bundle.setAgent(agent);
        bundle.setRuntime(runtime);
        bundle.setMemory(memory);
        return resolver.resolve(bundle);
    }

    private static AgentRuntimeEntity runtime(String contextPolicyMode, String auxiliaryModelRef) {
        AgentRuntimeEntity runtime = new AgentRuntimeEntity();
        runtime.setAgentName("context-config-test");
        runtime.setContextPolicyMode(contextPolicyMode);
        runtime.setAuxiliaryModelRef(auxiliaryModelRef);
        return runtime;
    }

    private static AgentMemoryEntity memory(
            String compactionModelRef,
            String memoryModelRef,
            String flushMode,
            Long flushIntervalMs) {
        AgentMemoryEntity memory = new AgentMemoryEntity();
        memory.setAgentName("context-config-test");
        memory.setCompactionModelRef(compactionModelRef);
        memory.setMemoryModelRef(memoryModelRef);
        memory.setMemoryFlushMode(flushMode);
        memory.setMemoryFlushIntervalMs(flushIntervalMs);
        return memory;
    }
}

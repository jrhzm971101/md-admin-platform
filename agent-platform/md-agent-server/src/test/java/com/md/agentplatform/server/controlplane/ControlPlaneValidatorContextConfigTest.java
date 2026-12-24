package com.md.agentplatform.server.controlplane;

import com.md.agentplatform.model.agent.entity.AgentEntity;
import com.md.agentplatform.model.agent.entity.AgentMemoryEntity;
import com.md.agentplatform.model.agent.entity.AgentRuntimeEntity;
import com.md.agentplatform.model.agent.entity.AgentWorkspaceEntity;
import com.md.agentplatform.model.agent.model.AgentDefinitionBundle;
import com.md.agentplatform.model.common.exception.ControlPlaneValidationException;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** 上下文策略与简化记忆模式保存前的枚举校验。 */
class ControlPlaneValidatorContextConfigTest {

    private final ControlPlaneValidator validator = new ControlPlaneValidator();

    @Test
    void rejectsUnknownContextPolicyMode() {
        AgentDefinitionBundle bundle = harnessBundle();
        AgentRuntimeEntity runtime = new AgentRuntimeEntity();
        runtime.setContextPolicyMode("SOMETIMES");
        bundle.setRuntime(runtime);

        ControlPlaneValidationException error = assertThrows(
                ControlPlaneValidationException.class,
                () -> validator.validate(bundle));

        assertTrue(error.getMessage().contains("context-policy-mode"));
    }

    @Test
    void rejectsUnknownMemoryFlushMode() {
        AgentDefinitionBundle bundle = harnessBundle();
        AgentMemoryEntity memory = new AgentMemoryEntity();
        memory.setMemoryFlushMode("HOURLY");
        bundle.setMemory(memory);

        ControlPlaneValidationException error = assertThrows(
                ControlPlaneValidationException.class,
                () -> validator.validate(bundle));

        assertTrue(error.getMessage().contains("memory-flush-mode"));
    }

    @Test
    void acceptsSupportedModesCaseInsensitively() {
        AgentDefinitionBundle bundle = harnessBundle();
        AgentRuntimeEntity runtime = new AgentRuntimeEntity();
        runtime.setContextPolicyMode("default");
        bundle.setRuntime(runtime);
        AgentMemoryEntity memory = new AgentMemoryEntity();
        memory.setMemoryFlushMode("compaction_only");
        bundle.setMemory(memory);

        assertDoesNotThrow(() -> validator.validate(bundle));
    }

    @Test
    void rejectsInvalidContextBudgetAndFlushInterval() {
        AgentDefinitionBundle bundle = harnessBundle();
        AgentRuntimeEntity runtime = new AgentRuntimeEntity();
        runtime.setMaxContextTokens(0);
        bundle.setRuntime(runtime);
        AgentMemoryEntity memory = new AgentMemoryEntity();
        memory.setMemoryFlushMode("ALWAYS");
        memory.setMemoryFlushIntervalMs(60_000L);
        bundle.setMemory(memory);

        ControlPlaneValidationException error = assertThrows(
                ControlPlaneValidationException.class,
                () -> validator.validate(bundle));

        assertTrue(error.getMessage().contains("max-context-tokens"));
        assertTrue(error.getMessage().contains("memory-flush-interval-ms"));
    }

    @Test
    void acceptsPositiveThrottledInterval() {
        AgentDefinitionBundle bundle = harnessBundle();
        AgentMemoryEntity memory = new AgentMemoryEntity();
        memory.setMemoryFlushMode("THROTTLED");
        memory.setMemoryFlushIntervalMs(600_000L);
        bundle.setMemory(memory);

        assertDoesNotThrow(() -> validator.validate(bundle));
    }

    @Test
    void rejectsHarnessOffPolicy() {
        AgentDefinitionBundle bundle = harnessBundle();
        AgentRuntimeEntity runtime = new AgentRuntimeEntity();
        runtime.setContextPolicyMode("OFF");
        bundle.setRuntime(runtime);

        ControlPlaneValidationException error = assertThrows(
                ControlPlaneValidationException.class,
                () -> validator.validate(bundle));

        assertTrue(error.getMessage().contains("不允许关闭上下文保护"));
    }

    @Test
    void validatesPerAgentIsolationScope() {
        AgentDefinitionBundle invalid = harnessBundle();
        AgentWorkspaceEntity workspace = new AgentWorkspaceEntity();
        workspace.setIsolationScope("TENANT");
        invalid.setWorkspace(workspace);
        ControlPlaneValidationException error = assertThrows(
                ControlPlaneValidationException.class,
                () -> validator.validate(invalid));
        assertTrue(error.getMessage().contains("隔离范围"));

        AgentDefinitionBundle valid = harnessBundle();
        AgentWorkspaceEntity normalized = new AgentWorkspaceEntity();
        normalized.setIsolationScope("agent");
        valid.setWorkspace(normalized);
        assertDoesNotThrow(() -> validator.validate(valid));
        assertTrue("AGENT".equals(normalized.getIsolationScope()));
    }

    private static AgentDefinitionBundle harnessBundle() {
        AgentEntity agent = new AgentEntity();
        agent.setAgentName("config-validation-test");
        agent.setAgentType("HARNESS");

        AgentDefinitionBundle bundle = new AgentDefinitionBundle();
        bundle.setAgent(agent);
        return bundle;
    }
}

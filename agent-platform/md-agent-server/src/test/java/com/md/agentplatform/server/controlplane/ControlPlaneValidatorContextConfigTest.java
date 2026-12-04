package com.md.agentplatform.server.controlplane;

import com.md.agentplatform.model.agent.entity.AgentEntity;
import com.md.agentplatform.model.agent.entity.AgentMemoryEntity;
import com.md.agentplatform.model.agent.entity.AgentRuntimeEntity;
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

    private static AgentDefinitionBundle harnessBundle() {
        AgentEntity agent = new AgentEntity();
        agent.setAgentName("config-validation-test");
        agent.setAgentType("HARNESS");

        AgentDefinitionBundle bundle = new AgentDefinitionBundle();
        bundle.setAgent(agent);
        return bundle;
    }
}

package com.md.agentplatform.server.controlplane;

import com.md.agentplatform.model.agent.entity.AgentEntity;
import com.md.agentplatform.model.agent.entity.AgentSubAgentEntity;
import com.md.agentplatform.model.agent.model.AgentDefinitionBundle;
import com.md.agentplatform.model.common.exception.ControlPlaneValidationException;
import com.md.agentplatform.server.controlplane.store.ControlPlaneStore;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.test.util.ReflectionTestUtils;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class ControlPlaneValidatorSubAgentTest {

    private final ControlPlaneStore store = mock(ControlPlaneStore.class);
    private final ControlPlaneValidator validator = new ControlPlaneValidator();

    @BeforeEach
    void setUp() {
        ReflectionTestUtils.setField(validator, "store", store);
    }

    @Test
    void acceptsHarnessSubAgent() {
        AgentDefinitionBundle parent = harnessBundle("parent", List.of("child-harness"));
        when(store.findAgent("child-harness")).thenReturn(agent("child-harness", "HARNESS"));

        assertDoesNotThrow(() -> validator.validate(parent));
    }

    @Test
    void rejectsHarnessSubAgentCycle() {
        AgentDefinitionBundle parent = harnessBundle("parent", List.of("child-harness"));
        when(store.findAgent("child-harness")).thenReturn(agent("child-harness", "HARNESS"));
        when(store.loadAgentBundle("child-harness"))
                .thenReturn(harnessBundle("child-harness", List.of("parent")));

        ControlPlaneValidationException error = assertThrows(
                ControlPlaneValidationException.class,
                () -> validator.validate(parent));

        assertTrue(error.getMessage().contains("引用形成循环"));
    }

    private static AgentEntity agent(String name, String type) {
        AgentEntity agent = new AgentEntity();
        agent.setAgentName(name);
        agent.setAgentType(type);
        return agent;
    }

    private static AgentDefinitionBundle harnessBundle(String name, List<String> subNames) {
        AgentDefinitionBundle bundle = new AgentDefinitionBundle();
        bundle.setAgent(agent(name, "HARNESS"));
        bundle.setSubAgents(subNames.stream().map(subName -> {
            AgentSubAgentEntity row = new AgentSubAgentEntity();
            row.setSubName(subName);
            return row;
        }).toList());
        return bundle;
    }
}

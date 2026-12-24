package com.md.agentplatform.server.agent;

import com.md.agentplatform.model.agent.entity.AgentSubAgentEntity;
import com.md.agentplatform.model.agent.model.AgentDefinition;
import org.junit.jupiter.api.Test;
import org.springframework.test.util.ReflectionTestUtils;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

class AgentDefinitionResolverSubAgentModeTest {

    @Test
    void mapsPerBindingWorkspaceModeWithoutAffectingIsolatedChildren() {
        AgentDefinition definition = new AgentDefinition();
        definition.setName("parent");
        AgentSubAgentEntity shared = sub("code_agent", "shared");
        AgentSubAgentEntity isolated = sub("k8s_agent", null);
        AgentSubAgentEntity unknown = sub("log_agent", "unexpected");

        ReflectionTestUtils.invokeMethod(
                new AgentDefinitionResolver(),
                "applySubAgents",
                definition,
                List.of(shared, isolated, unknown));

        assertThat(definition.getSubAgents())
                .containsExactly("code_agent", "k8s_agent", "log_agent");
        assertThat(definition.getSubAgentWorkspaceModes())
                .containsEntry("code_agent", "SHARED")
                .containsEntry("k8s_agent", "ISOLATED")
                .containsEntry("log_agent", "ISOLATED");
    }

    private static AgentSubAgentEntity sub(String name, String mode) {
        AgentSubAgentEntity row = new AgentSubAgentEntity();
        row.setSubName(name);
        row.setWorkspaceMode(mode);
        return row;
    }
}

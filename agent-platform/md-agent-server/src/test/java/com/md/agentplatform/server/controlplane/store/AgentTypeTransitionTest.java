package com.md.agentplatform.server.controlplane.store;

import com.md.agentplatform.model.agent.entity.AgentWorkspaceEntity;
import com.md.agentplatform.model.agent.model.AgentDefinitionBundle;
import com.md.agentplatform.model.common.exception.ControlPlaneValidationException;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class AgentTypeTransitionTest {

    @Test
    void allowsReactToHarnessUpgradeWithWorkspace() {
        AgentDefinitionBundle bundle = new AgentDefinitionBundle();
        AgentWorkspaceEntity workspace = new AgentWorkspaceEntity();
        workspace.setWorkspacePath("code_agent");
        bundle.setWorkspace(workspace);

        assertThatCode(() -> MyBatisControlPlaneStore.validateAgentTypeTransition(
                "REACT", "HARNESS", bundle)).doesNotThrowAnyException();
    }

    @Test
    void rejectsReactUpgradeWithoutWorkspace() {
        assertThatThrownBy(() -> MyBatisControlPlaneStore.validateAgentTypeTransition(
                "REACT", "HARNESS", new AgentDefinitionBundle()))
                .isInstanceOf(ControlPlaneValidationException.class)
                .hasMessageContaining("workspace");
    }

    @Test
    void rejectsDowngradeThatWouldDropHarnessState() {
        assertThatThrownBy(() -> MyBatisControlPlaneStore.validateAgentTypeTransition(
                "HARNESS", "REACT", new AgentDefinitionBundle()))
                .isInstanceOf(ControlPlaneValidationException.class)
                .hasMessageContaining("仅支持 REACT → HARNESS");
    }
}

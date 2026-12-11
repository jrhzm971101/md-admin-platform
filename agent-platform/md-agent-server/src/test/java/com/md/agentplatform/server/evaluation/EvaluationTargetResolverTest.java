package com.md.agentplatform.server.evaluation;

import com.md.agentplatform.model.evaluation.EvaluationDimension;
import com.md.agentplatform.model.evaluation.EvaluationTargetType;
import com.md.agentplatform.model.agent.entity.AgentEntity;
import com.md.agentplatform.server.controlplane.store.ControlPlaneStore;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.Map;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class EvaluationTargetResolverTest {

    private final ControlPlaneStore store = mock(ControlPlaneStore.class);
    private final EvaluationTargetResolver resolver = new EvaluationTargetResolver(store);

    @BeforeEach
    void setUp() {
        AgentEntity react = new AgentEntity();
        react.setAgentName("customer-service");
        react.setAgentType("REACT");
        when(store.findAgent("customer-service")).thenReturn(react);

        AgentEntity harness = new AgentEntity();
        harness.setAgentName("harness-agent");
        harness.setAgentType("HARNESS");
        when(store.findAgent("harness-agent")).thenReturn(harness);
    }

    @Test
    void promptAndToolDimensionsCanUseAgentOrWorkflow() {
        var agent = resolver.normalize(
                Map.of("type", "AGENT", "agentId", "customer-service"),
                EvaluationDimension.TOOL);
        var workflow = resolver.normalize(
                Map.of("type", "WORKFLOW", "workflowKey", "refund-check"),
                EvaluationDimension.TOOL);

        assertThat(agent.type()).isEqualTo(EvaluationTargetType.AGENT);
        assertThat(agent.agentId()).isEqualTo("customer-service");
        assertThat(workflow.type()).isEqualTo(EvaluationTargetType.WORKFLOW);
        assertThat(workflow.workflowKey()).isEqualTo("refund-check");
    }

    @Test
    void harnessAgentIsASeparateTargetType() {
        var harness = resolver.normalize(
                Map.of(
                        "type", "HARNESS_AGENT",
                        "agentId", "harness-agent",
                        "waitForSubagents", true,
                        "subagentWaitMs", 60000),
                EvaluationDimension.LONG_TASK);

        assertThat(harness.type()).isEqualTo(EvaluationTargetType.HARNESS_AGENT);
        assertThat(harness.agentId()).isEqualTo("harness-agent");
        assertThat(harness.waitForSubagents()).isTrue();
        assertThat(harness.subagentWaitMs()).isEqualTo(60000);
    }

    @Test
    void plainAgentAndHarnessTargetsDoNotMix() {
        assertThatThrownBy(() -> resolver.normalize(
                Map.of("type", "HARNESS_AGENT", "agentId", "customer-service"),
                EvaluationDimension.TOOL))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("HARNESS Agent");

        assertThatThrownBy(() -> resolver.normalize(
                Map.of("type", "AGENT", "agentId", "harness-agent"),
                EvaluationDimension.TOOL))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("HARNESS_AGENT");
    }

    @Test
    void ragTargetCarriesModeAndRequiredReference() {
        var model = resolver.normalize(
                Map.of(
                        "type", "RAG",
                        "mode", "MODEL",
                        "modelRef", "default-model",
                        "limit", 8),
                EvaluationDimension.RAG_MODEL);
        var agent = resolver.normalize(
                Map.of(
                        "type", "RAG",
                        "mode", "AGENT",
                        "agentId", "rag-agent",
                        "limit", 6),
                EvaluationDimension.RAG_AGENT);

        assertThat(model.mode()).isEqualTo("MODEL");
        assertThat(model.modelRef()).isEqualTo("default-model");
        assertThat(agent.mode()).isEqualTo("AGENT");
        assertThat(agent.agentId()).isEqualTo("rag-agent");
        assertThat(agent.limit()).isEqualTo(6);
    }

    @Test
    void targetTypeIsExplicitAndCannotBeInferredFromRefs() {
        assertThatThrownBy(() -> resolver.normalize(
                Map.of("agentId", "customer-service"),
                EvaluationDimension.TOOL))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("目标类型");
    }

    @Test
    void dimensionRejectsUnsupportedTargetType() {
        assertThatThrownBy(() -> resolver.normalize(
                Map.of("type", "WORKFLOW", "workflowKey", "wf"),
                EvaluationDimension.RAG_MODEL))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("不允许");
    }

    @Test
    void ragModeMustMatchDimension() {
        assertThatThrownBy(() -> resolver.normalize(
                Map.of(
                        "type", "RAG",
                        "mode", "AGENT",
                        "agentId", "rag-agent"),
                EvaluationDimension.RAG_MODEL))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("RAG MODEL");
    }

    @Test
    void multipleAgentDimensionsShareOneTarget() {
        var target = resolver.normalize(
                Map.of("type", "HARNESS_AGENT", "agentId", "harness-agent"),
                List.of(
                        EvaluationDimension.PROMPT,
                        EvaluationDimension.TOOL,
                        EvaluationDimension.LONG_TASK));

        assertThat(target.type()).isEqualTo(EvaluationTargetType.HARNESS_AGENT);
        assertThat(target.agentId()).isEqualTo("harness-agent");
    }

    @Test
    void incompatibleDimensionFamiliesAreRejected() {
        assertThatThrownBy(() -> resolver.normalize(
                Map.of("type", "AGENT", "agentId", "customer-service"),
                List.of(EvaluationDimension.TOOL, EvaluationDimension.RAG_MODEL)))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("没有共同");
    }
}

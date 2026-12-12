package com.md.agentplatform.server.controlplane;

import com.md.agentplatform.model.agent.entity.AgentEntity;
import com.md.agentplatform.model.agent.model.AgentDefinitionBundle;
import com.md.agentplatform.model.channel.entity.ChannelEntity;
import com.md.agentplatform.model.resource.entity.McpServerEntity;
import com.md.agentplatform.model.resource.entity.ModelEntity;
import com.md.agentplatform.model.resource.entity.PromptEntity;
import com.md.agentplatform.model.resource.entity.SkillMetaEntity;
import com.md.agentplatform.model.workflow.entity.WorkflowEntity;
import com.md.agentplatform.server.controlplane.store.ControlPlaneStore;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class ControlPlaneReadModelTest {

    @Test
    void loadsOneSnapshotAndReusesItAcrossReadMethods() {
        ControlPlaneStore store = storeWithOneOfEach();
        ControlPlaneReadModel readModel = new ControlPlaneReadModel(store);

        AgentDefinitionBundle bundle = readModel.agentBundle("agent-a");
        PromptEntity prompt = readModel.prompt("prompt-a");
        ModelEntity model = readModel.model("model-a");
        readModel.prompts();
        readModel.models();

        assertSame(bundle, readModel.agentBundle("agent-a"));
        assertEquals("prompt-a", prompt.getPromptKey());
        assertEquals("model-a", model.getModelKey());
        verify(store, times(1)).loadAllAgentBundles();
        verify(store, times(1)).listPrompts();
        verify(store, times(1)).listModels();
    }

    @Test
    void invalidateForcesTheNextReadToReloadFromTheStore() {
        ControlPlaneStore store = storeWithOneOfEach();
        ControlPlaneReadModel readModel = new ControlPlaneReadModel(store);

        readModel.agents();
        readModel.invalidate();
        readModel.agents();

        verify(store, times(2)).loadAllAgentBundles();
        verify(store, times(2)).listAgents();
    }

    private static ControlPlaneStore storeWithOneOfEach() {
        ControlPlaneStore store = mock(ControlPlaneStore.class);
        AgentEntity agent = new AgentEntity();
        agent.setAgentName("agent-a");
        AgentDefinitionBundle bundle = new AgentDefinitionBundle();
        bundle.setAgent(agent);

        PromptEntity prompt = new PromptEntity();
        prompt.setPromptKey("prompt-a");
        ModelEntity model = new ModelEntity();
        model.setModelKey("model-a");
        SkillMetaEntity skill = new SkillMetaEntity();
        skill.setSkillName("skill-a");
        McpServerEntity mcp = new McpServerEntity();
        mcp.setServerName("mcp-a");
        ChannelEntity channel = new ChannelEntity();
        channel.setChannelId("channel-a");
        WorkflowEntity workflow = new WorkflowEntity();
        workflow.setWorkflowKey("workflow-a");

        when(store.loadAllAgentBundles()).thenReturn(List.of(bundle));
        when(store.listAgents()).thenReturn(List.of(agent));
        when(store.listPrompts()).thenReturn(List.of(prompt));
        when(store.listModels()).thenReturn(List.of(model));
        when(store.listSkillMetas()).thenReturn(List.of(skill));
        when(store.listMcpServers()).thenReturn(List.of(mcp));
        when(store.listChannels()).thenReturn(List.of(channel));
        when(store.listWorkflows()).thenReturn(List.of(workflow));
        return store;
    }
}

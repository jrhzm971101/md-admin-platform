package com.md.agentplatform.server.workspace;

import io.agentscope.core.agent.Agent;
import io.agentscope.core.agent.RuntimeContext;
import io.agentscope.core.event.AgentEvent;
import io.agentscope.core.middleware.AgentInput;
import io.agentscope.harness.agent.sandbox.Sandbox;
import io.agentscope.harness.agent.sandbox.SandboxAcquireResult;
import org.junit.jupiter.api.Test;
import org.mockito.InOrder;
import reactor.core.publisher.Flux;

import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class WorkspaceConfigSyncMiddlewareTest {

    @Test
    void projectsConfigBeforeRunAndPersistsSkillsAfterRun() {
        WorkspaceConfigService service = mock(WorkspaceConfigService.class);
        Sandbox sandbox = mock(Sandbox.class);
        SandboxAcquireResult acquired = SandboxAcquireResult.selfManaged(sandbox);
        RuntimeContext ctx = RuntimeContext.builder().userId("alice").build();
        ctx.put(SandboxAcquireResult.class, acquired);
        Agent agent = mock(Agent.class);
        when(agent.getName()).thenReturn("writer");
        AgentEvent event = mock(AgentEvent.class);

        List<AgentEvent> events = new WorkspaceConfigSyncMiddleware(service, "writer")
                .onAgent(agent, ctx, new AgentInput(List.of()), in -> Flux.just(event))
                .collectList()
                .block();

        assertThat(events).containsExactly(event);
        InOrder order = inOrder(service);
        order.verify(service).syncToSandbox("writer", "alice", sandbox);
        order.verify(service).syncFromSandbox("writer", sandbox);
    }

    @Test
    void persistsSkillsEvenWhenAgentStreamFails() {
        WorkspaceConfigService service = mock(WorkspaceConfigService.class);
        Sandbox sandbox = mock(Sandbox.class);
        SandboxAcquireResult acquired = SandboxAcquireResult.selfManaged(sandbox);
        RuntimeContext ctx = RuntimeContext.builder().userId("alice").build();
        ctx.put(SandboxAcquireResult.class, acquired);
        Agent agent = mock(Agent.class);
        when(agent.getName()).thenReturn("writer");
        when(service.syncFromSandbox("writer", sandbox)).thenReturn(1);

        assertThatThrownBy(() -> new WorkspaceConfigSyncMiddleware(service, "writer")
                .onAgent(agent, ctx, new AgentInput(List.of()),
                        in -> Flux.error(new IllegalStateException("model failed")))
                .collectList()
                .block())
                .isInstanceOf(IllegalStateException.class)
                .hasMessage("model failed");

        verify(service).syncFromSandbox("writer", sandbox);
    }
}

package com.md.agentplatform.server.channel;

import com.md.agentplatform.model.runtime.entity.AgentRunExecutionEntity;
import com.md.agentplatform.server.config.AgentPlatformProperties;
import com.md.agentplatform.server.runtime.AgentInstanceId;
import com.md.agentplatform.server.runtime.AgentRunCoordinator;
import com.md.agentplatform.server.runtime.AgentRunExecutionStore;
import com.md.agentplatform.server.trace.AgentTraceRegistry;
import io.agentscope.core.agent.RuntimeContext;
import io.agentscope.core.message.Msg;
import io.agentscope.core.message.MsgRole;
import io.agentscope.harness.agent.HarnessAgent;
import io.agentscope.harness.agent.gateway.Gateway;
import io.agentscope.harness.agent.gateway.MsgContext;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import reactor.core.publisher.Mono;

import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class CoordinatedGatewayTest {

    private AgentRunCoordinator coordinator;

    @AfterEach
    void tearDown() {
        if (coordinator != null) {
            coordinator.shutdown();
        }
    }

    @Test
    void officialGatewayRunUsesSameLeaseAndPassesRunIdToFramework() {
        AgentRunExecutionStore store = mock(AgentRunExecutionStore.class);
        when(store.acquire(any(AgentRunExecutionEntity.class)))
                .thenAnswer(invocation -> invocation.getArgument(0));
        when(store.markDone(anyString(), anyString(), anyLong())).thenReturn(true);

        AgentPlatformProperties properties = new AgentPlatformProperties();
        properties.setInstanceId("gateway-owner");
        coordinator = new AgentRunCoordinator(store, properties, new AgentInstanceId(properties));

        Gateway delegate = mock(Gateway.class);
        HarnessAgent agent = mock(HarnessAgent.class);
        when(delegate.run(any(), anyList(), any(), any(), any()))
                .thenReturn(Mono.just(msg("网关回复")));

        CoordinatedGateway gateway = new CoordinatedGateway(
                delegate, coordinator, Map.of("agent-a", agent), "agent-a");
        MsgContext context = new MsgContext(
                "wecom", null, "room-1", null, null,
                Map.of("agentId", "agent-a"), "user-1");

        Msg result = gateway.run(context, List.of(msg("你好"))).block();

        assertNotNull(result);
        assertEquals("网关回复", result.getTextContent());

        ArgumentCaptor<AgentRunExecutionEntity> execution = ArgumentCaptor.forClass(AgentRunExecutionEntity.class);
        verify(store).acquire(execution.capture());
        assertEquals("agent-a", execution.getValue().getAgentName());
        assertEquals("user-1", execution.getValue().getUserId());
        assertEquals(context.canonicalKey(), execution.getValue().getSessionId());
        verify(store).markDone(
                eq(execution.getValue().getRunId()), eq("gateway-owner"), anyLong());

        ArgumentCaptor<RuntimeContext> runtime = ArgumentCaptor.forClass(RuntimeContext.class);
        verify(delegate).run(any(), anyList(), any(), runtime.capture(), any());
        assertEquals(execution.getValue().getRunId(),
                AgentTraceRegistry.peekRunId(runtime.getValue()));
    }

    private static Msg msg(String text) {
        return Msg.builder().role(MsgRole.USER).textContent(text).build();
    }
}

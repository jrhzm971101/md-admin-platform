package com.md.agentplatform.server.agent;

import com.md.agentplatform.server.chat.PendingConfirmationStore;
import com.md.agentplatform.server.runtime.AgentRunCoordinator;
import com.md.agentplatform.server.permission.RuleContextCompiler;
import com.md.agentplatform.server.trace.AgentTraceRegistry;
import io.agentscope.core.agent.RuntimeContext;
import io.agentscope.core.event.AgentEvent;
import io.agentscope.harness.agent.HarnessAgent;
import org.junit.jupiter.api.Test;
import org.springframework.test.util.ReflectionTestUtils;
import reactor.core.publisher.Flux;

import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Supplier;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class AgentManagerSubagentGateWiringTest {

    @SuppressWarnings("unchecked")
    @Test
    void rootIdentityIsBoundBeforeHarnessCopiesRuntimeContext() {
        AgentManager manager = new AgentManager();
        SubagentRunTracker tracker = new SubagentRunTracker();
        HarnessAgent harness = mock(HarnessAgent.class);
        AgentRunCoordinator coordinator = mock(AgentRunCoordinator.class);
        AgentRunBootstrapTraceRecorder bootstrap = mock(AgentRunBootstrapTraceRecorder.class);
        Map<String, io.agentscope.core.agent.Agent> agents =
                (Map<String, io.agentscope.core.agent.Agent>)
                        ReflectionTestUtils.getField(manager, "agents");
        agents.put("parent_agent", harness);
        ReflectionTestUtils.setField(manager, "subagentRunTracker", tracker);
        ReflectionTestUtils.setField(
                manager,
                "subagentRunBarrier",
                new SubagentRunBarrier(tracker, PendingConfirmationStore.inMemory()));
        ReflectionTestUtils.setField(manager, "runCoordinator", coordinator);
        ReflectionTestUtils.setField(manager, "bootstrapTraceRecorder", bootstrap);
        ReflectionTestUtils.setField(manager, "permissionCompiler", mock(RuleContextCompiler.class));

        when(coordinator.execute(
                anyString(), any(RuntimeContext.class), any(Supplier.class), any(Runnable.class),
                any(Runnable.class))).thenAnswer(invocation -> {
                    Supplier<Flux<AgentEvent>> factory = invocation.getArgument(2);
                    return factory.get();
                });
        when(bootstrap.recordIfMissing(
                any(), any(RuntimeContext.class), anyList(), any(Flux.class)))
                .thenAnswer(invocation -> invocation.getArgument(3));
        AtomicReference<String> boundAtHarnessCall = new AtomicReference<>();
        when(harness.streamEvents(anyList(), any(RuntimeContext.class))).thenAnswer(invocation -> {
            RuntimeContext copied = invocation.getArgument(1);
            boundAtHarnessCall.set(tracker.parentRunId(copied));
            return Flux.empty();
        });
        RuntimeContext ctx = RuntimeContext.builder()
                .userId("admin")
                .sessionId("console-parent")
                .put(AgentTraceRegistry.RUN_ID_ATTR, "run-parent")
                .build();

        manager.stream("parent_agent", List.of(), ctx).blockLast();

        assertEquals("run-parent", boundAtHarnessCall.get(),
                "rootRunId 必须在 Harness.streamEvents 复制上下文之前写入，"
                        + "否则自定义 middleware 和子 Agent 都收不到父级归属");
    }
}

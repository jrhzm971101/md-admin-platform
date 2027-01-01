package com.md.agentplatform.server.agent.middleware;

import com.md.agentplatform.model.trace.model.AgentTraceRun;
import com.md.agentplatform.server.agent.SubagentRunTracker;
import com.md.agentplatform.server.agent.SubagentRunTracker.ChildStatus;
import com.md.agentplatform.server.config.PlatformRuntimeProperties;
import com.md.agentplatform.server.trace.AgentTraceRegistry;
import io.agentscope.core.agent.Agent;
import io.agentscope.core.agent.RuntimeContext;
import io.agentscope.core.event.AgentResultEvent;
import io.agentscope.core.message.GenerateReason;
import io.agentscope.core.message.Msg;
import io.agentscope.core.message.MsgRole;
import io.agentscope.core.middleware.AgentInput;
import org.junit.jupiter.api.Test;
import reactor.core.publisher.Flux;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class SubagentTraceContinuationTest {

    @Test
    void traceStaysOpenWhileChildrenRunAndFinishesInTheContinuationInvocation() {
        AgentTraceRegistry registry = new AgentTraceRegistry();
        AgentTraceRuntime runtime =
                new AgentTraceRuntime(registry, new PlatformRuntimeProperties());
        SubagentRunTracker tracker = new SubagentRunTracker();
        AgentLifecycleTraceMiddleware middleware =
                new AgentLifecycleTraceMiddleware(runtime, tracker);
        Agent agent = mock(Agent.class);
        when(agent.getName()).thenReturn("parent_agent");
        RuntimeContext ctx = RuntimeContext.builder()
                .userId("admin")
                .sessionId("console-parent")
                .put(AgentTraceRegistry.RUN_ID_ATTR, "run-parent")
                .build();
        tracker.bindRootContext(ctx, "parent_agent", "console-parent", "turn-parent");
        tracker.markRunning("run-parent", "sub-child", "child_agent", null);

        Msg preliminary = Msg.builder()
                .role(MsgRole.ASSISTANT)
                .textContent("等待子任务")
                .generateReason(GenerateReason.MODEL_STOP)
                .build();
        middleware.onAgent(
                        agent,
                        ctx,
                        new AgentInput(List.of()),
                        ignored -> Flux.just(new AgentResultEvent(preliminary)))
                .blockLast();

        AgentTraceRun run = registry.recent(1).get(0);
        assertEquals(AgentTraceRun.STATUS_RUNNING, run.getStatus(),
                "还有活跃子任务时，父链路不能提前标记 SUCCESS");

        tracker.finish(
                "run-parent", "sub-child", "child_agent",
                ChildStatus.SUCCESS, "完成", null);
        tracker.acknowledge("run-parent", java.util.Set.of("sub-child"));
        ctx.put(SubagentRunTracker.CONTINUATION_ATTR, Boolean.TRUE);
        Msg completed = Msg.builder()
                .role(MsgRole.ASSISTANT)
                .textContent("汇总完成")
                .generateReason(GenerateReason.MODEL_STOP)
                .build();
        middleware.onAgent(
                        agent,
                        ctx,
                        new AgentInput(List.of()),
                        ignored -> Flux.just(new AgentResultEvent(completed)))
                .blockLast();

        assertEquals(AgentTraceRun.STATUS_SUCCESS, run.getStatus());
        assertEquals(1, registry.recent(10).stream()
                .filter(item -> item.getRunId().equals("run-parent")).count());
    }

    @Test
    void approvalResumedChildRunKeepsParentRunId() {
        AgentTraceRegistry registry = new AgentTraceRegistry();
        AgentTraceRuntime runtime =
                new AgentTraceRuntime(registry, new PlatformRuntimeProperties());
        SubagentRunTracker tracker = new SubagentRunTracker();
        AgentLifecycleTraceMiddleware middleware =
                new AgentLifecycleTraceMiddleware(runtime, tracker);
        Agent childAgent = mock(Agent.class);
        when(childAgent.getName()).thenReturn("nine_data_agent");
        RuntimeContext childCtx = RuntimeContext.builder()
                .userId("admin")
                .sessionId("sub-child")
                .put(AgentTraceRegistry.RUN_ID_ATTR, "run-child-resume")
                .put(SubagentRunTracker.ROOT_RUN_ID_ATTR, "run-parent")
                .build();
        Msg done = Msg.builder()
                .role(MsgRole.ASSISTANT)
                .textContent("子任务结果")
                .generateReason(GenerateReason.MODEL_STOP)
                .build();

        middleware.onAgent(
                        childAgent,
                        childCtx,
                        new AgentInput(List.of()),
                        ignored -> Flux.just(new AgentResultEvent(done)))
                .blockLast();

        AgentTraceRun childRun = registry.get("run-child-resume");
        assertEquals("run-parent", childRun.getParentRunId(),
                "审批恢复出来的子 run 必须挂回原父链路，不能成为独立顶层链路");
        assertEquals(AgentTraceRun.STATUS_SUCCESS, childRun.getStatus());
    }

    @Test
    void earlyRegistrationOfResumedChildKeepsParentRunId() {
        AgentTraceRegistry registry = new AgentTraceRegistry();
        AgentTraceRuntime runtime =
                new AgentTraceRuntime(registry, new PlatformRuntimeProperties());
        Agent childAgent = mock(Agent.class);
        when(childAgent.getName()).thenReturn("nine_data_agent");
        RuntimeContext childCtx = RuntimeContext.builder()
                .userId("admin")
                .sessionId("sub-child")
                .put(SubagentRunTracker.ROOT_RUN_ID_ATTR, "run-parent")
                .build();

        runtime.startRunEarly(
                childAgent, childCtx, List.of(), "run-child-early", "subagent");

        assertEquals("run-parent", registry.get("run-child-early").getParentRunId(),
                "ChatStreamService 提前登记子 run 时也必须挂回父链路");
    }
}

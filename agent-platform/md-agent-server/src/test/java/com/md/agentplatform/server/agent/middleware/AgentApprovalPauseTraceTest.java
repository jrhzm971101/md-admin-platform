package com.md.agentplatform.server.agent.middleware;

import com.md.agentplatform.model.trace.model.AgentTraceRun;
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

class AgentApprovalPauseTraceTest {

    @Test
    void permissionAskingDoesNotFinalizeTraceAsSuccess() {
        AgentTraceRegistry registry = new AgentTraceRegistry();
        TraceMiddlewareHarness harness = new TraceMiddlewareHarness(
                registry, new PlatformRuntimeProperties());
        Agent agent = mock(Agent.class);
        when(agent.getName()).thenReturn("code_agent");
        RuntimeContext ctx = RuntimeContext.builder()
                .userId("admin")
                .sessionId("console-push")
                .build();
        Msg asking = Msg.builder()
                .role(MsgRole.ASSISTANT)
                .textContent("等待用户确认 git-push")
                .generateReason(GenerateReason.PERMISSION_ASKING)
                .build();

        harness.onAgent(
                        agent,
                        ctx,
                        new AgentInput(List.of()),
                        ignored -> Flux.just(new AgentResultEvent(asking)))
                .blockLast();

        AgentTraceRun run = registry.recent(1).get(0);
        assertEquals(AgentTraceRun.STATUS_RUNNING, run.getStatus(),
                "等待审批不是业务成功，原链路应保持运行中并以同一 runId 在审批后继续");
        assertEquals(0L, run.getEndedAtMs());

        RuntimeContext resumedCtx = RuntimeContext.builder()
                .userId("admin")
                .sessionId("console-push")
                .put(AgentTraceRegistry.RUN_ID_ATTR, run.getRunId())
                .put(AgentTraceRegistry.TRACE_RUN_ATTR, run)
                .build();
        Msg completed = Msg.builder()
                .role(MsgRole.ASSISTANT)
                .textContent("已推送")
                .generateReason(GenerateReason.MODEL_STOP)
                .build();
        harness.onAgent(
                        agent,
                        resumedCtx,
                        new AgentInput(List.of()),
                        ignored -> Flux.just(new AgentResultEvent(completed)))
                .blockLast();

        assertEquals(AgentTraceRun.STATUS_SUCCESS, run.getStatus(),
                "审批恢复沿用原 runId，应在同一条链路里完成最终收口");
    }
}

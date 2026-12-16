package com.md.agentplatform.server.agent;

import com.md.agentplatform.model.trace.model.AgentTraceErrorCode;
import com.md.agentplatform.model.trace.model.AgentTraceRun;
import com.md.agentplatform.server.trace.AgentTraceRegistry;
import io.agentscope.core.agent.Agent;
import io.agentscope.core.agent.RuntimeContext;
import org.junit.jupiter.api.Test;
import reactor.core.publisher.Flux;

import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class AgentRunBootstrapTraceRecorderTest {

    @Test
    void sandboxFailureBeforeMiddlewareStillLeavesFailedTrace() {
        AgentTraceRegistry registry = new AgentTraceRegistry();
        AgentRunBootstrapTraceRecorder recorder = new AgentRunBootstrapTraceRecorder(registry);
        Agent agent = mock(Agent.class);
        when(agent.getName()).thenReturn("harness_test");
        String runId = "run-20261208t130000000+0800-boot01";
        RuntimeContext ctx = RuntimeContext.builder()
                .sessionId("session-1")
                .userId("admin")
                .put(AgentTraceRegistry.RUN_ID_ATTR, runId)
                .put(AgentTraceRegistry.SOURCE_ATTR, AgentTraceRun.SOURCE_CONSOLE)
                .build();

        recorder.recordIfMissing(
                        agent,
                        ctx,
                        List.of(),
                        Flux.error(new RuntimeException(
                                "Failed to create sandbox: Kubernetes unavailable")))
                .onErrorResume(error -> Flux.empty())
                .blockLast();

        AgentTraceRun run = registry.get(runId);
        assertThat(run).isNotNull();
        assertThat(run.getStatus()).isEqualTo(AgentTraceRun.STATUS_FAILED);
        assertThat(run.getErrorCode()).isEqualTo(AgentTraceErrorCode.SANDBOX_ERROR.name());
        assertThat(run.getError()).contains("Failed to create sandbox");
        assertThat(run.getEvents()).hasSize(2);
    }

    @Test
    void preRegisteredRunIsFinishedRatherThanLeftRunningWhenBootstrapFails() {
        AgentTraceRegistry registry = new AgentTraceRegistry();
        AgentRunBootstrapTraceRecorder recorder = new AgentRunBootstrapTraceRecorder(registry);
        Agent agent = mock(Agent.class);
        when(agent.getName()).thenReturn("harness_test");
        String runId = "run-20261216t140000000+0800-early1";
        RuntimeContext ctx = RuntimeContext.builder()
                .sessionId("session-1")
                .userId("admin")
                .put(AgentTraceRegistry.RUN_ID_ATTR, runId)
                .put(AgentTraceRegistry.SOURCE_ATTR, AgentTraceRun.SOURCE_CONSOLE)
                .build();

        AgentTraceRun preRegistered = registry.start(
                "harness_test",
                AgentTraceRun.AGENT_KIND_HARNESS,
                "session-1",
                "admin",
                Map.of("messageCount", 1),
                runId,
                AgentTraceRun.SOURCE_CONSOLE);
        assertThat(preRegistered.getStatus()).isEqualTo(AgentTraceRun.STATUS_RUNNING);

        recorder.recordIfMissing(
                        agent,
                        ctx,
                        List.of(),
                        Flux.error(new RuntimeException("sandbox create failed")))
                .onErrorResume(error -> Flux.empty())
                .blockLast();

        AgentTraceRun run = registry.live(runId);
        assertThat(run).isSameAs(preRegistered);
        assertThat(run.getStatus()).isEqualTo(AgentTraceRun.STATUS_FAILED);
        assertThat(run.getErrorCode()).isEqualTo(AgentTraceErrorCode.SANDBOX_ERROR.name());
        assertThat(run.getEvents()).hasSize(2);
    }
}

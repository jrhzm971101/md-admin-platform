package com.md.agentplatform.server.agent.middleware;

import com.md.agentplatform.model.trace.model.AgentTraceEvent;
import com.md.agentplatform.model.trace.model.AgentTraceRun;
import com.md.agentplatform.server.chat.SubagentProgressBroker;
import com.md.agentplatform.server.config.PlatformRuntimeProperties;
import com.md.agentplatform.server.trace.AgentTraceRegistry;
import io.agentscope.core.agent.Agent;
import io.agentscope.core.agent.RuntimeContext;
import io.agentscope.core.event.ToolResultEndEvent;
import io.agentscope.core.event.ToolResultStartEvent;
import io.agentscope.core.message.ToolResultState;
import io.agentscope.core.message.ToolUseBlock;
import io.agentscope.core.middleware.ActingInput;
import io.agentscope.core.middleware.AgentInput;
import org.junit.jupiter.api.Test;
import reactor.core.publisher.Flux;

import java.util.List;
import java.util.Map;
import java.util.concurrent.CopyOnWriteArrayList;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class AgentRunTraceSummaryModeTest {

    @Test
    void ordinarySuccessfulToolsAreFoldedIntoOneSummaryStage() {
        PlatformRuntimeProperties props = new PlatformRuntimeProperties();
        props.getTrace().setToolDetailMode("SUMMARY");
        AgentTraceRegistry registry = new AgentTraceRegistry();
        AgentRunTraceMiddleware middleware = new AgentRunTraceMiddleware(registry, props);
        Agent agent = mock(Agent.class);
        when(agent.getName()).thenReturn("t_agent");
        RuntimeContext ctx = RuntimeContext.builder().sessionId("s1").userId("u1").build();

        middleware.onAgent(agent, ctx, new AgentInput(List.of()), in ->
                        middleware.onActing(agent, ctx,
                                new ActingInput(List.of(
                                        new ToolUseBlock("c1", "read_file",
                                                Map.of("path", "a.java")),
                                        new ToolUseBlock("c2", "execute",
                                                Map.of("command", "mvn test")))),
                                ignored -> Flux.just(
                                        new ToolResultStartEvent("r1", "c1", "read_file"),
                                        new ToolResultEndEvent("r1", "c1", "read_file",
                                                ToolResultState.SUCCESS),
                                        new ToolResultStartEvent("r1", "c2", "execute"),
                                        new ToolResultEndEvent("r1", "c2", "execute",
                                                ToolResultState.SUCCESS))))
                .blockLast();

        AgentTraceRun run = registry.recent(1).get(0);
        List<AgentTraceEvent> started = run.getEvents().stream()
                .filter(event -> AgentTraceEvent.PHASE_ACTING.equals(event.phase()))
                .filter(event -> !event.isTerminal())
                .toList();
        assertEquals(2, started.size(),
                "关键命令单独成节点，普通 read_file 折叠为一条汇总");
        assertTrue(started.stream().anyMatch(event ->
                String.valueOf(event.input().get("tool")).equals("execute")));
        assertFalse(started.stream().anyMatch(event ->
                String.valueOf(event.title()).contains("read_file")));

        AgentTraceEvent folded = started.stream()
                .filter(event -> Boolean.TRUE.equals(event.input().get("folded")))
                .findFirst().orElseThrow();
        assertEquals("常规工具调用汇总 · 1 项", folded.title());
        Map<?, ?> counts = (Map<?, ?>) folded.input().get("tools");
        assertEquals(1, ((Number) counts.get("t_agent · read_file")).intValue());
    }

    @Test
    void failedOrdinaryToolIsStillKeptForDebugging() {
        PlatformRuntimeProperties props = new PlatformRuntimeProperties();
        props.getTrace().setToolDetailMode("SUMMARY");
        AgentTraceRegistry registry = new AgentTraceRegistry();
        AgentRunTraceMiddleware middleware = new AgentRunTraceMiddleware(registry, props);
        Agent agent = mock(Agent.class);
        when(agent.getName()).thenReturn("t_agent");
        RuntimeContext ctx = RuntimeContext.builder().sessionId("s2").userId("u1").build();

        middleware.onAgent(agent, ctx, new AgentInput(List.of()), in ->
                        middleware.onActing(agent, ctx,
                                new ActingInput(List.of(
                                        new ToolUseBlock("c1", "read_file",
                                                Map.of("path", "missing.txt")))),
                                ignored -> Flux.just(
                                        new ToolResultStartEvent("r1", "c1", "read_file"),
                                        new ToolResultEndEvent("r1", "c1", "read_file",
                                                ToolResultState.ERROR))))
                .blockLast();

        AgentTraceRun run = registry.recent(1).get(0);
        List<AgentTraceEvent> acting = run.getEvents().stream()
                .filter(event -> AgentTraceEvent.PHASE_ACTING.equals(event.phase()))
                .toList();
        assertEquals(2, acting.size(), "失败工具必须补记 STARTED + COMPLETED 一对事件");
        assertEquals("read_file", acting.get(0).input().get("tool"));
        assertEquals("ERROR", acting.get(1).output().get("state"));
    }

    @Test
    void harnessProgressOnlyPublishesKeyActionsAndFailures() {
        PlatformRuntimeProperties props = new PlatformRuntimeProperties();
        AgentTraceRegistry registry = new AgentTraceRegistry();
        List<SubagentProgressBroker.ToolAction> actions = new CopyOnWriteArrayList<>();
        SubagentProgressBroker broker = new SubagentProgressBroker() {
            @Override
            public void publishToolAction(ToolAction action) {
                actions.add(action);
            }
        };
        AgentRunTraceMiddleware middleware =
                new AgentRunTraceMiddleware(registry, props, null, broker);
        middleware.registerAgentKind("t_agent", AgentTraceRun.AGENT_KIND_HARNESS);
        Agent agent = mock(Agent.class);
        when(agent.getName()).thenReturn("t_agent");
        RuntimeContext ctx = RuntimeContext.builder().sessionId("s3").userId("u1").build();

        middleware.onAgent(agent, ctx, new AgentInput(List.of()), in ->
                        middleware.onActing(agent, ctx,
                                new ActingInput(List.of(
                                        new ToolUseBlock("c1", "read_file",
                                                Map.of("path", "a.java")),
                                        new ToolUseBlock("c2", "execute",
                                                Map.of("command", "mvn test")))),
                                ignored -> Flux.just(
                                        new ToolResultStartEvent("r1", "c1", "read_file"),
                                        new ToolResultEndEvent("r1", "c1", "read_file",
                                                ToolResultState.SUCCESS),
                                        new ToolResultStartEvent("r1", "c2", "execute"),
                                        new ToolResultEndEvent("r1", "c2", "execute",
                                                ToolResultState.SUCCESS))))
                .blockLast();

        assertEquals(2, actions.size(), "只应发布关键命令的开始与结束");
        assertEquals("execute", actions.get(0).name());
        assertEquals("start", actions.get(0).phase());
        assertEquals("end", actions.get(1).phase());
        assertEquals("SUCCESS", actions.get(1).state());
        assertTrue(actions.stream().noneMatch(action -> "read_file".equals(action.name())));
    }
}

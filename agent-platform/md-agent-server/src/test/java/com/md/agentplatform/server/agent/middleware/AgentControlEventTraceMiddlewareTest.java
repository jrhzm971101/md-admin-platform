package com.md.agentplatform.server.agent.middleware;

import com.md.agentplatform.model.trace.model.AgentTraceRun;
import com.md.agentplatform.model.trace.model.AgentTraceEvent;
import com.md.agentplatform.server.config.PlatformRuntimeProperties;
import com.md.agentplatform.server.trace.AgentTraceRegistry;
import io.agentscope.core.agent.Agent;
import io.agentscope.core.agent.RuntimeContext;
import io.agentscope.core.event.ConfirmResult;
import io.agentscope.core.event.CustomEvent;
import io.agentscope.core.event.RequireUserConfirmEvent;
import io.agentscope.core.event.UserConfirmResultEvent;
import io.agentscope.core.message.ToolUseBlock;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class AgentControlEventTraceMiddlewareTest {

    @Test
    void customEventsAreIgnoredUntilAConcreteWhitelistIsDefined() {
        AgentTraceRegistry registry = new AgentTraceRegistry();
        AgentTraceRun run = registry.start("t_agent", AgentTraceRun.AGENT_KIND_HARNESS,
                "s-custom", "admin", Map.of("messages", List.of()));
        RuntimeContext ctx = RuntimeContext.builder()
                .sessionId("s-custom").userId("admin").build();
        ctx.put(AgentTraceRuntime.RUN_STATE_KEY, new AgentTraceRunState(run, null));
        AgentControlEventTraceMiddleware middleware =
                new AgentControlEventTraceMiddleware(
                        new AgentTraceRuntime(registry, new PlatformRuntimeProperties()));

        middleware.onAgentEvent(null, ctx, new CustomEvent("state_updated", Map.of("state", "busy")));

        assertEquals(1, run.getEvents().size(), "除 run 根事件外，不应为自定义事件写入节点");
    }

    @Test
    void confirmationAndDecisionEventsArePersistedIntoTheTrace() {
        AgentTraceRegistry registry = new AgentTraceRegistry();
        AgentTraceRun run = registry.start("t_agent", AgentTraceRun.AGENT_KIND_HARNESS,
                "s-confirm", "admin", Map.of("messages", List.of()));
        RuntimeContext ctx = RuntimeContext.builder().sessionId("s-confirm").userId("admin").build();
        ctx.put(AgentTraceRuntime.RUN_STATE_KEY,
                new AgentTraceRunState(run, null));
        Agent agent = mock(Agent.class);
        when(agent.getName()).thenReturn("t_agent");
        AgentControlEventTraceMiddleware middleware =
                new AgentControlEventTraceMiddleware(
                        new AgentTraceRuntime(registry, new PlatformRuntimeProperties()));
        ToolUseBlock call = new ToolUseBlock(
                "call-confirm", "ninedata-list-datasource", Map.of("environment", "cameroon-uat"));

        middleware.onAgentEvent(agent, ctx,
                new RequireUserConfirmEvent("reply-confirm", List.of(call)));
        middleware.onAgentEvent(agent, ctx,
                new UserConfirmResultEvent("reply-confirm",
                        List.of(new ConfirmResult(true, call))));

        AgentTraceRun saved = registry.recent(1).get(0);
        assertTrue(saved.getEvents().stream().anyMatch(event ->
                "等待工具确认 · ninedata-list-datasource".equals(event.title())));
        assertTrue(saved.getEvents().stream().anyMatch(event ->
                "用户确认工具调用 · 已允许".equals(event.title())));
        assertTrue(saved.getEvents().stream().anyMatch(event ->
                "ninedata-list-datasource".equals(event.input().get("tool"))));
        assertTrue(saved.getEvents().stream().anyMatch(event ->
                AgentTraceEvent.PHASE_CONTROL.equals(event.phase())
                        && "REQUIRE_USER_CONFIRM".equals(
                                event.metadata().get("frameworkEventType"))));
    }
}

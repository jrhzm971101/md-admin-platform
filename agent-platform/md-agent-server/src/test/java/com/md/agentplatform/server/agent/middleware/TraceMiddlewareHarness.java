package com.md.agentplatform.server.agent.middleware;

import com.md.agentplatform.server.analytics.AnalyticsTelemetryService;
import com.md.agentplatform.server.chat.SubagentProgressBroker;
import com.md.agentplatform.server.config.PlatformRuntimeProperties;
import com.md.agentplatform.server.trace.AgentTraceRegistry;
import io.agentscope.core.agent.Agent;
import io.agentscope.core.agent.RuntimeContext;
import io.agentscope.core.event.AgentEvent;
import io.agentscope.core.middleware.ActingInput;
import io.agentscope.core.middleware.AgentInput;
import io.agentscope.core.middleware.ModelCallInput;
import io.agentscope.core.middleware.ReasoningInput;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;

import java.util.List;
import java.util.Map;
import java.util.function.Function;

/**
 * Test-only composition of the four production trace middlewares.
 *
 * <p>Tests exercise the real implementations; this class exists only to keep direct hook calls
 * readable without constructing each middleware at every call site.
 */
final class TraceMiddlewareHarness {

    private final AgentTraceRuntime runtime;
    private final AgentLifecycleTraceMiddleware lifecycle;
    private final AgentReasoningTraceMiddleware reasoning;
    private final AgentActingTraceMiddleware acting;
    private final AgentControlEventTraceMiddleware control;

    TraceMiddlewareHarness(AgentTraceRegistry registry, PlatformRuntimeProperties properties) {
        this(new AgentTraceRuntime(registry, properties));
    }

    TraceMiddlewareHarness(
            AgentTraceRegistry registry,
            PlatformRuntimeProperties properties,
            AnalyticsTelemetryService telemetry) {
        this(new AgentTraceRuntime(registry, properties, telemetry));
    }

    TraceMiddlewareHarness(
            AgentTraceRegistry registry,
            PlatformRuntimeProperties properties,
            AnalyticsTelemetryService telemetry,
            SubagentProgressBroker broker) {
        this(new AgentTraceRuntime(registry, properties, telemetry, broker));
    }

    private TraceMiddlewareHarness(AgentTraceRuntime runtime) {
        this.runtime = runtime;
        this.lifecycle = new AgentLifecycleTraceMiddleware(runtime);
        this.reasoning = new AgentReasoningTraceMiddleware(runtime);
        this.acting = new AgentActingTraceMiddleware(runtime);
        this.control = new AgentControlEventTraceMiddleware(runtime);
    }

    void registerAgentKind(String agentName, String agentKind) {
        runtime.registerAgentKind(agentName, agentKind);
    }

    void registerAgentContextPolicy(
            String agentName, String mode, Integer maxContextTokens) {
        runtime.registerAgentContextPolicy(agentName, mode, maxContextTokens);
    }

    void registerAgentContextPolicy(
            String agentName, String mode, Integer maxContextTokens,
            String memoryFlushMode, Long memoryFlushIntervalMs) {
        runtime.registerAgentContextPolicy(
                agentName, mode, maxContextTokens, memoryFlushMode, memoryFlushIntervalMs);
    }

    void registerAgentResources(
            String agentName, List<String> skills, List<String> mcpServers) {
        runtime.registerAgentResources(agentName, skills, mcpServers);
    }

    void registerToolIdentities(
            String agentName, Map<String, AgentTraceRuntime.ToolIdentity> identities) {
        runtime.registerToolIdentities(agentName, identities);
    }

    void registerSkillToolGroups(
            String agentName, List<AgentTraceRuntime.SkillToolGroupBinding> groups) {
        runtime.registerSkillToolGroups(agentName, groups);
    }

    Flux<AgentEvent> onAgent(
            Agent agent, RuntimeContext ctx, AgentInput input,
            Function<AgentInput, Flux<AgentEvent>> next) {
        return lifecycle.onAgent(agent, ctx, input, next);
    }

    Flux<AgentEvent> onReasoning(
            Agent agent, RuntimeContext ctx, ReasoningInput input,
            Function<ReasoningInput, Flux<AgentEvent>> next) {
        return reasoning.onReasoning(agent, ctx, input, next);
    }

    Flux<AgentEvent> onModelCall(
            Agent agent, RuntimeContext ctx, ModelCallInput input,
            Function<ModelCallInput, Flux<AgentEvent>> next) {
        return reasoning.onModelCall(agent, ctx, input, next);
    }

    Flux<AgentEvent> onActing(
            Agent agent, RuntimeContext ctx, ActingInput input,
            Function<ActingInput, Flux<AgentEvent>> next) {
        return acting.onActing(agent, ctx, input, next);
    }

    Mono<String> onSystemPrompt(Agent agent, RuntimeContext ctx, String systemPrompt) {
        return lifecycle.onSystemPrompt(agent, ctx, systemPrompt);
    }

    void onAgentEvent(Agent agent, RuntimeContext ctx, AgentEvent event) {
        control.onAgentEvent(agent, ctx, event);
    }
}

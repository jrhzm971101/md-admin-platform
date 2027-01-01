package com.md.agentplatform.server.agent.middleware;

import com.md.agentplatform.model.trace.model.AgentTraceRun;
import com.md.agentplatform.server.analytics.AnalyticsTelemetryService;
import com.md.agentplatform.server.agent.SubagentRunTracker;
import com.md.agentplatform.server.chat.SubagentProgressBroker;
import com.md.agentplatform.server.config.PlatformRuntimeProperties;
import com.md.agentplatform.server.trace.AgentTraceRegistry;
import com.md.agentplatform.server.workspace.CodeReviewService;
import io.agentscope.core.agent.Agent;
import io.agentscope.core.agent.RuntimeContext;
import io.agentscope.core.message.Msg;
import io.agentscope.harness.agent.HarnessAgent;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;

import java.util.List;
import java.util.Map;

/**
 * Trace 采集的共享依赖与装配期目录。
 *
 * <p>这里刻意不实现任何 Middleware hook。生命周期、推理、工具和控制事件分别由
 * {@link AgentLifecycleTraceMiddleware}、{@link AgentReasoningTraceMiddleware}、
 * {@link AgentActingTraceMiddleware}、{@link AgentControlEventTraceMiddleware} 负责；
 * per-run 状态挂在 {@link #RUN_STATE_KEY}，不会落在这个共享 bean 的实例字段上。
 */
@Component
public class AgentTraceRuntime {

    static final String RUN_STATE_KEY = "md.trace.runState";

    public record ToolIdentity(String category, String resourceName) {
    }

    public record SkillToolGroupBinding(
            String groupKey,
            String skillName,
            List<String> toolNames) {
    }

    private final AgentTraceRegistry traceRegistry;
    private final PlatformRuntimeProperties runtimeProperties;
    private final AgentTraceCatalog catalog = new AgentTraceCatalog();
    private final TracePayloadFormatter payloadFormatter;
    private final TraceToolPayloads toolPayloads;
    private final TraceSkillActivation skillActivation;
    private final TraceTelemetryRecorder telemetry;

    @Autowired
    public AgentTraceRuntime(
            AgentTraceRegistry traceRegistry,
            PlatformRuntimeProperties runtimeProperties,
            AnalyticsTelemetryService analyticsTelemetry,
            SubagentProgressBroker progressBroker,
            ObjectProvider<CodeReviewService> codeReviewServiceProvider) {
        this.traceRegistry = traceRegistry;
        this.runtimeProperties = runtimeProperties;
        this.payloadFormatter = new TracePayloadFormatter(runtimeProperties);
        this.toolPayloads = new TraceToolPayloads(payloadFormatter);
        this.skillActivation = new TraceSkillActivation(catalog);
        this.telemetry = new TraceTelemetryRecorder(
                analyticsTelemetry, progressBroker, codeReviewServiceProvider, catalog);
    }

    AgentTraceRuntime(AgentTraceRegistry traceRegistry,
                      PlatformRuntimeProperties runtimeProperties) {
        this(traceRegistry, runtimeProperties, null, null, null);
    }

    AgentTraceRuntime(AgentTraceRegistry traceRegistry,
                      PlatformRuntimeProperties runtimeProperties,
                      AnalyticsTelemetryService analyticsTelemetry,
                      SubagentProgressBroker progressBroker) {
        this(traceRegistry, runtimeProperties, analyticsTelemetry, progressBroker, null);
    }

    AgentTraceRuntime(AgentTraceRegistry traceRegistry,
                      PlatformRuntimeProperties runtimeProperties,
                      AnalyticsTelemetryService analyticsTelemetry) {
        this(traceRegistry, runtimeProperties, analyticsTelemetry, null, null);
    }

    public void registerAgentKind(String agentName, String agentKind) {
        catalog.registerAgentKind(agentName, agentKind);
    }

    public void registerAgentContextPolicy(
            String agentName, String mode, Integer maxContextTokens) {
        registerAgentContextPolicy(agentName, mode, maxContextTokens, null, null);
    }

    public void registerAgentContextPolicy(
            String agentName,
            String mode,
            Integer maxContextTokens,
            String memoryFlushMode,
            Long memoryFlushIntervalMs) {
        catalog.registerContextPolicy(agentName, new AgentTraceCatalog.ContextPolicy(
                mode, maxContextTokens, memoryFlushMode, memoryFlushIntervalMs));
    }

    public void registerAgentResources(
            String agentName, List<String> skills, List<String> mcpServers) {
        catalog.registerResources(agentName, skills, mcpServers);
    }

    public void registerToolIdentities(
            String agentName, Map<String, ToolIdentity> identities) {
        catalog.registerTools(agentName, identities);
    }

    public void registerSkillToolGroups(
            String agentName, List<SkillToolGroupBinding> groups) {
        catalog.registerSkillGroups(agentName, groups);
    }

    /** 页面对话入口在真正进入 ReAct 前先建 run，避免初始化窗口内链路 404。 */
    public AgentTraceRun startRunEarly(
            Agent agent,
            RuntimeContext ctx,
            List<Msg> msgs,
            String runId,
            String source) {
        if (agent == null || ctx == null || traceRegistry == null
                || runId == null || runId.isBlank()) {
            return null;
        }
        AgentTraceRun existing = traceRegistry.live(runId);
        AgentTraceRun run = existing != null
                ? existing
                : traceRegistry.start(
                        agent.getName(),
                        agentKind(agent),
                        ctx.getSessionId(),
                        ctx.getUserId(),
                        payloadFormatter.describeMessages(msgs == null ? List.of() : msgs),
                        runId,
                        source,
                        null,
                        null,
                        childParentRunId(ctx),
                        null);
        AgentTraceRegistry.attachTraceRun(ctx, run);
        return run;
    }

    private static String childParentRunId(RuntimeContext ctx) {
        String sessionId = ctx == null ? null : ctx.getSessionId();
        if (sessionId == null || !sessionId.startsWith("sub-")) {
            return null;
        }
        String parentRunId = ctx.get(SubagentRunTracker.ROOT_RUN_ID_ATTR);
        return parentRunId == null || parentRunId.isBlank() ? null : parentRunId;
    }

    String agentKind(Agent agent) {
        if (agent != null) {
            String registered = catalog.agentKind(agent.getName());
            if (registered != null) {
                return registered;
            }
        }
        return agent instanceof HarnessAgent
                ? AgentTraceRun.AGENT_KIND_HARNESS
                : AgentTraceRun.AGENT_KIND_REACT;
    }

    AgentTraceRegistry traceRegistry() {
        return traceRegistry;
    }

    PlatformRuntimeProperties runtimeProperties() {
        return runtimeProperties;
    }

    AgentTraceCatalog catalog() {
        return catalog;
    }

    TracePayloadFormatter payloadFormatter() {
        return payloadFormatter;
    }

    TraceToolPayloads toolPayloads() {
        return toolPayloads;
    }

    TraceSkillActivation skillActivation() {
        return skillActivation;
    }

    TraceTelemetryRecorder telemetry() {
        return telemetry;
    }
}

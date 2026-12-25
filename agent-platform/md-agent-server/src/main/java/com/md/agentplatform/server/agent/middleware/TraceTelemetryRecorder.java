package com.md.agentplatform.server.agent.middleware;

import com.md.admin.common.core.web.RequestIdentity;
import com.md.agentplatform.server.analytics.AnalyticsTelemetryService;
import com.md.agentplatform.server.analytics.entity.ModelCallFactEntity;
import com.md.agentplatform.server.analytics.entity.ToolCallFactEntity;
import com.md.agentplatform.server.chat.SubagentProgressBroker;
import com.md.agentplatform.server.workspace.CodeReviewService;
import io.agentscope.core.agent.Agent;
import io.agentscope.core.agent.RuntimeContext;
import io.agentscope.core.event.ModelCallEndEvent;
import io.agentscope.core.model.ChatUsage;
import org.slf4j.LoggerFactory;
import org.slf4j.MDC;
import org.springframework.beans.factory.ObjectProvider;

import java.util.Locale;
import java.util.UUID;

/** 运营事实、实时进度与代码审查基线。只做旁路记录，不影响主 Agent 事件流。 */
final class TraceTelemetryRecorder {

    private final AnalyticsTelemetryService analyticsTelemetry;
    private final SubagentProgressBroker progressBroker;
    private final ObjectProvider<CodeReviewService> codeReviewProvider;
    private final AgentTraceCatalog catalog;

    TraceTelemetryRecorder(
            AnalyticsTelemetryService analyticsTelemetry,
            SubagentProgressBroker progressBroker,
            ObjectProvider<CodeReviewService> codeReviewProvider,
            AgentTraceCatalog catalog) {
        this.analyticsTelemetry = analyticsTelemetry;
        this.progressBroker = progressBroker;
        this.codeReviewProvider = codeReviewProvider;
        this.catalog = catalog;
    }

    AgentTraceRuntime.ToolIdentity toolIdentity(
            String agentName, String toolName, java.util.Map<String, Object> stageInput) {
        if ("agent_spawn".equals(toolName)) {
            Object target = stageInput == null ? null : stageInput.get("targetAgent");
            return new AgentTraceRuntime.ToolIdentity(
                    "SUBAGENT", target == null ? null : String.valueOf(target));
        }
        if ("load_skill_through_path".equals(toolName)) {
            Object skillId = stageInput == null ? null : stageInput.get("skillId");
            return new AgentTraceRuntime.ToolIdentity(
                    "SKILL", skillId == null ? null : String.valueOf(skillId));
        }
        return catalog.tools(agentName)
                .getOrDefault(toolName, new AgentTraceRuntime.ToolIdentity("LOCAL", null));
    }

    void recordResourceLoads(String agentName, AgentTraceRunState state) {
        if (analyticsTelemetry == null || state == null || agentName == null
                || !state.resourceOwners.add(agentName)) {
            return;
        }
        String requestId = MDC.get(RequestIdentity.MDC_KEY);
        String traceId = MDC.get(RequestIdentity.TRACE_MDC_KEY);
        for (String skill : catalog.skills(agentName)) {
            analyticsTelemetry.recordResource(
                    state.traceRun.getRunId(), requestId, traceId, agentName,
                    state.traceRun.getUserId(), state.traceRun.getSource(),
                    "SKILL", skill, "LOADED");
        }
        for (String mcp : catalog.mcpServers(agentName)) {
            analyticsTelemetry.recordResource(
                    state.traceRun.getRunId(), requestId, traceId, agentName,
                    state.traceRun.getUserId(), state.traceRun.getSource(),
                    "MCP", mcp, "CONNECTED");
        }
    }

    void recordModelCall(
            AgentTraceRunState state,
            Agent agent,
            String modelKey,
            String provider,
            String modelName,
            ChatUsage usage,
            long latencyMs,
            String status,
            String errorCode,
            String callId,
            String reason) {
        if (analyticsTelemetry == null || state == null) {
            return;
        }
        ModelCallFactEntity fact = new ModelCallFactEntity();
        fact.setCallId(blankToNull(callId) == null ? "model-" + UUID.randomUUID() : callId);
        fact.setRequestId(MDC.get(RequestIdentity.MDC_KEY));
        fact.setTraceId(MDC.get(RequestIdentity.TRACE_MDC_KEY));
        fact.setRunId(state.traceRun.getRunId());
        fact.setParentRunId(state.traceRun.getParentRunId());
        fact.setOccurredAtMs(System.currentTimeMillis());
        fact.setProvider(blankToNull(provider));
        fact.setModelKey(blankToNull(modelKey));
        fact.setModelName(blankToNull(modelName));
        fact.setOperationType(operationType(state, agent, reason));
        fact.setAgentName(agent == null ? state.traceRun.getAgentName() : agent.getName());
        fact.setUserId(state.traceRun.getUserId());
        fact.setSource(state.traceRun.getSource());
        fact.setLatencyMs(Math.max(0L, latencyMs));
        fact.setStatus(status == null ? "ERROR" : status);
        fact.setErrorCode(errorCode);
        if (usage != null) {
            fact.setInputTokens(Math.max(0, usage.getInputTokens()));
            fact.setCachedTokens(Math.max(0, usage.getCachedTokens()));
            fact.setCacheCreationTokens(Math.max(0, usage.getCacheCreationTokens()));
            fact.setOutputTokens(Math.max(0, usage.getOutputTokens()));
            fact.setReasoningTokens(Math.max(0, usage.getReasoningTokens()));
            fact.setToolPromptTokens(Math.max(0, usage.getToolUsePromptTokens()));
            int total = usage.getTotalTokens() > 0
                    ? usage.getTotalTokens()
                    : usage.getInputTokens() + usage.getOutputTokens();
            fact.setTotalTokens(Math.max(0, total));
            fact.setUpstreamDurationMs(Math.max(0L, Math.round(usage.getTime())));
        }
        analyticsTelemetry.recordModelCall(fact);
    }

    void recordToolCall(
            AgentTraceRunState state,
            String agentName,
            String callId,
            String toolName,
            AgentTraceRuntime.ToolIdentity identity,
            long durationMs,
            String resultState) {
        if (analyticsTelemetry == null || state == null || toolName == null) {
            return;
        }
        AgentTraceRuntime.ToolIdentity resolved = identity == null
                ? toolIdentity(agentName, toolName, java.util.Map.of()) : identity;
        ToolCallFactEntity fact = new ToolCallFactEntity();
        fact.setCallId(callId);
        fact.setRequestId(MDC.get(RequestIdentity.MDC_KEY));
        fact.setTraceId(MDC.get(RequestIdentity.TRACE_MDC_KEY));
        fact.setRunId(state.traceRun.getRunId());
        fact.setAgentName(agentName);
        fact.setUserId(state.traceRun.getUserId());
        fact.setSource(state.traceRun.getSource());
        fact.setToolName(toolName);
        fact.setToolCategory(resolved.category());
        fact.setResourceName(blankToNull(resolved.resourceName()));
        fact.setDurationMs(Math.max(0L, durationMs));
        fact.setStatus("SUCCESS".equals(resultState) ? "SUCCESS" : resultState);
        fact.setErrorCode("SUCCESS".equals(resultState) ? null : resultState);
        fact.setOccurredAtMs(System.currentTimeMillis());
        analyticsTelemetry.recordToolCall(fact);
    }

    void publishChildProgress(
            AgentTraceRunState state,
            Agent agent,
            int iteration,
            String phase,
            String tool,
            String summary,
            String progressState) {
        if (progressBroker == null || state == null || state.traceRun == null
                || agent == null || !state.isSubagentForProgress(agent)) {
            return;
        }
        String bridgeRunId = state.progressRunId();
        if (bridgeRunId == null || bridgeRunId.isBlank()) {
            return;
        }
        progressBroker.publish(new SubagentProgressBroker.ChildProgress(
                bridgeRunId,
                agent.getName(),
                iteration,
                phase,
                tool == null ? "" : tool,
                summary == null ? "" : summary,
                progressState == null ? "running" : progressState,
                System.currentTimeMillis()));
    }

    void publishToolAction(
            AgentTraceRunState state,
            String callId,
            String tool,
            String summary,
            String phase,
            String stateName,
            String kind) {
        if (progressBroker == null || state == null) {
            return;
        }
        String bridgeRunId = state.progressRunId();
        if (bridgeRunId == null || bridgeRunId.isBlank() || summary == null
                || summary.isBlank()) {
            return;
        }
        progressBroker.publishToolAction(new SubagentProgressBroker.ToolAction(
                bridgeRunId, callId, tool, summary, phase, stateName, kind,
                System.currentTimeMillis()));
    }

    void captureCodeReviewBaseline(
            Agent agent, RuntimeContext ctx, AgentTraceRunState state) {
        if (state == null || ctx == null || agent == null || codeReviewProvider == null
                || state.traceRun == null) {
            return;
        }
        try {
            if (!state.isRootAgent(agent)
                    || !"harness".equals(catalog.agentKind(agent.getName()))) {
                return;
            }
            CodeReviewService service = codeReviewProvider.getIfAvailable();
            if (service != null) {
                service.ensureBaseline(
                        agent.getName(), ctx.getUserId(), ctx.getSessionId(),
                        state.traceRun.getRunId());
            }
        } catch (Exception error) {
            LoggerFactory.getLogger(TraceTelemetryRecorder.class)
                    .debug("[CodeReview] 捕获基线失败: {}", error.getMessage());
        }
    }

    static String reasonOf(ModelCallEndEvent event) {
        Object reason = event.getMetadata() == null
                ? null : event.getMetadata().get(io.agentscope.core.event.AgentEvent.METADATA_GENERATE_REASON);
        return reason == null ? null : String.valueOf(reason).toUpperCase(Locale.ROOT);
    }

    private static String operationType(AgentTraceRunState state, Agent agent, String reason) {
        if (agent != null && !state.traceRun.getAgentName().equals(agent.getName())) {
            return "SUBAGENT";
        }
        if (reason != null) {
            if (reason.contains("COMPACT")) return "COMPACTION";
            if (reason.contains("MEMORY")) return "MEMORY";
            if (reason.contains("TITLE")) return "TITLE";
        }
        return "CHAT";
    }

    private static String blankToNull(String value) {
        return value == null || value.isBlank() ? null : value;
    }
}

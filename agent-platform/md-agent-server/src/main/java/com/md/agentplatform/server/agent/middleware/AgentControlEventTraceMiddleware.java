package com.md.agentplatform.server.agent.middleware;

import com.md.agentplatform.model.trace.model.AgentTraceEvent;
import io.agentscope.core.agent.Agent;
import io.agentscope.core.agent.RuntimeContext;
import io.agentscope.core.event.AgentEvent;
import io.agentscope.core.event.AllToolsDeniedEvent;
import io.agentscope.core.event.CustomEvent;
import io.agentscope.core.event.ExceedMaxItersEvent;
import io.agentscope.core.event.ExternalExecutionResultEvent;
import io.agentscope.core.event.HintBlockEvent;
import io.agentscope.core.event.RequestStopEvent;
import io.agentscope.core.event.RequireExternalExecutionEvent;
import io.agentscope.core.event.RequireUserConfirmEvent;
import io.agentscope.core.event.SubagentExposedEvent;
import io.agentscope.core.event.UserConfirmResultEvent;
import io.agentscope.core.message.GenerateReason;
import io.agentscope.core.message.ToolUseBlock;
import io.agentscope.core.middleware.MiddlewareBase;
import io.agentscope.harness.agent.context.ContextManifest;
import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.EnumSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * 框架控制/人工确认事件采集。
 *
 * <p>使用框架 {@code onAgentEvent} 的生产边界通知，按 eventId 幂等去重（子 Agent 事件会
 * 在子、父两侧被观察到）。它只采集 hook 看不到的控制语义，不重复记录工具和推理阶段。
 */
@Component
public class AgentControlEventTraceMiddleware implements MiddlewareBase {

    private final AgentTraceRuntime runtime;

    public AgentControlEventTraceMiddleware(AgentTraceRuntime runtime) {
        this.runtime = runtime;
    }

    @Override
    public Set<ExtensionPoint> activePoints() {
        return EnumSet.of(ExtensionPoint.ON_AGENT_EVENT);
    }

    @Override
    public void onAgentEvent(Agent agent, RuntimeContext ctx, AgentEvent event) {
        if (ctx == null || event == null) {
            return;
        }
        AgentTraceRunState state = ctx.get(AgentTraceRuntime.RUN_STATE_KEY);
        if (state == null || state.traceRun() == null
                || !state.markControlEventSeen(event.getId())) {
            return;
        }
        Observation observation = observe(event);
        if (observation == null) {
            return;
        }
        String agentName = agent == null ? null : agent.getName();
        String sessionId = ctx.getSessionId();
        Map<String, Object> metadata = TraceEventMetadata.framework(
                agentName,
                sessionId,
                event.getType().name(),
                event.getSource(),
                observation.toolName(),
                observation.title());
        Map<String, Object> input = new LinkedHashMap<>();
        input.put("controlEvent", event.getType().name());
        if (event.getId() != null) input.put("eventId", event.getId());
        if (event.getSource() != null) input.put("source", event.getSource());
        if (event.getExecution() != null) {
            input.put("executionAgentId", event.getExecution().agentId());
            input.put("executionSessionId", event.getExecution().sessionId());
            input.put("executionTurnId", event.getExecution().turnId());
            input.put("executionRunId", event.getExecution().runId());
        }
        input.put("agent", agentName);
        input.put("agentSession", sessionId);
        input.put("actionSummary", observation.title());
        if (observation.toolName() != null) input.put("tool", observation.toolName());
        input.putAll(observation.input());

        long at = System.currentTimeMillis();
        int stageSeq = runtime.traceRegistry().beginStage(
                state.traceRun(),
                AgentTraceEvent.PHASE_CONTROL,
                observation.title(),
                at,
                input,
                metadata);
        if (stageSeq > 0) {
            runtime.traceRegistry().endStage(
                    state.traceRun(), stageSeq, 0L, observation.output(), null, metadata);
        }
    }

    private Observation observe(AgentEvent event) {
        String toolName = null;
        Map<String, Object> input = new LinkedHashMap<>();
        Map<String, Object> output = new LinkedHashMap<>();
        String title;
        if (event instanceof RequireUserConfirmEvent confirm) {
            title = "等待工具确认 · " + toolNames(confirm.getToolCalls());
            toolName = firstToolName(confirm.getToolCalls(), "tool_confirm");
            input.put("replyId", confirm.getReplyId());
            input.put("tools", toolSummaries(confirm.getToolCalls()));
            output.put("state", "WAITING_CONFIRMATION");
        } else if (event instanceof UserConfirmResultEvent result) {
            boolean approved = !result.getConfirmResults().isEmpty()
                    && result.getConfirmResults().stream().allMatch(item -> item.isConfirmed());
            title = approved ? "用户确认工具调用 · 已允许" : "用户确认工具调用 · 已拒绝";
            toolName = firstResultToolName(result);
            input.put("replyId", result.getReplyId());
            output.put("state", approved ? "APPROVED" : "REJECTED");
            output.put("resultCount", result.getConfirmResults().size());
        } else if (event instanceof AllToolsDeniedEvent denied) {
            title = "工具调用全部被拒绝";
            toolName = firstToolName(denied.getDeniedToolCalls(), "tool_confirm");
            input.put("tools", toolSummaries(denied.getDeniedToolCalls()));
            output.put("state", "DENIED");
        } else if (event instanceof RequestStopEvent stop) {
            if (stop.getGenerateReason() == GenerateReason.PERMISSION_ASKING) {
                title = "等待工具确认（执行暂停）";
                output.put("state", "WAITING_CONFIRMATION");
                output.put("pause", true);
            } else {
                title = "收到停止请求";
                output.put("state", "STOP_REQUESTED");
            }
        } else if (event instanceof ExceedMaxItersEvent max) {
            title = "达到最大迭代次数";
            output.put("state", "EXCEED_MAX_ITERS");
            output.put("maxIters", max.getMaxIters());
            output.put("iter", max.getCurrentIter());
        } else if (event instanceof RequireExternalExecutionEvent external) {
            title = "请求外部执行 · " + toolNames(external.getToolCalls());
            toolName = firstToolName(external.getToolCalls(), "external_execution");
            input.put("replyId", external.getReplyId());
            input.put("tools", toolSummaries(external.getToolCalls()));
            output.put("state", "WAITING_EXTERNAL_EXECUTION");
        } else if (event instanceof ExternalExecutionResultEvent external) {
            title = "外部执行完成";
            toolName = "external_execution";
            input.put("replyId", external.getReplyId());
            output.put("state", "EXTERNAL_EXECUTION_COMPLETED");
            output.put("resultCount", external.getToolResults() == null
                    ? 0 : external.getToolResults().size());
        } else if (event instanceof SubagentExposedEvent) {
            title = "子 Agent 已暴露";
            output.put("state", "SUBAGENT_EXPOSED");
        } else if (event instanceof HintBlockEvent hint) {
            title = "系统提示 · " + (hint.getHintSource() == null
                    ? "runtime" : hint.getHintSource());
            input.put("hintSource", hint.getHintSource());
            input.put("hint", runtime.payloadFormatter().digestText(hint.getHint()));
            output.put("state", "HINT");
        } else if (event instanceof CustomEvent custom
                && "context_build".equals(custom.getName())) {
            ContextManifest manifest = contextManifest(custom.getValue());
            if (manifest == null || manifest.transforms() == null
                    || !manifest.transforms().contains("history_compaction")) {
                return null;
            }
            title = "HARNESS 上下文压缩";
            toolName = "context_build";
            input.put("modelCallId", text(custom.getValue().get("model_call_id")));
            input.put("purpose", text(custom.getValue().get("purpose")));
            input.put("model", manifest.model());
            input.put("transforms", manifest.transforms());
            output.put("state", "COMPACTED");
            output.put("contextSource", "harness_compaction");
            output.put("contextBudgetTokens", manifest.inputLimit());
            output.put("contextTokensAfter", manifest.estimatedInputTokens());
            output.put("contextCountingMethod", manifest.countingMethod());
            output.put("contextExact", manifest.exact());
            output.put("contextTransforms", manifest.transforms());
        } else {
            return null;
        }
        return new Observation(title, toolName, input, output);
    }

    private static List<Map<String, Object>> toolSummaries(List<ToolUseBlock> tools) {
        if (tools == null || tools.isEmpty()) {
            return List.of();
        }
        List<Map<String, Object>> result = new ArrayList<>();
        for (ToolUseBlock tool : tools) {
            if (tool == null) continue;
            Map<String, Object> row = new LinkedHashMap<>();
            row.put("id", tool.getId());
            row.put("name", tool.getName());
            if (tool.getInput() != null) row.put("input", tool.getInput());
            result.add(row);
        }
        return result;
    }

    private static String firstToolName(List<ToolUseBlock> tools, String fallback) {
        if (tools == null) return fallback;
        return tools.stream()
                .filter(tool -> tool != null && tool.getName() != null && !tool.getName().isBlank())
                .map(ToolUseBlock::getName)
                .findFirst()
                .orElse(fallback);
    }

    private static ContextManifest contextManifest(Map<String, Object> value) {
        Object manifest = value == null ? null : value.get("context_manifest");
        return manifest instanceof ContextManifest typed ? typed : null;
    }

    private static String text(Object value) {
        return value == null ? null : String.valueOf(value);
    }

    private static String toolNames(List<ToolUseBlock> tools) {
        if (tools == null || tools.isEmpty()) return "unknown";
        return tools.stream()
                .filter(tool -> tool != null && tool.getName() != null && !tool.getName().isBlank())
                .map(ToolUseBlock::getName)
                .distinct()
                .reduce((left, right) -> left + "、" + right)
                .orElse("unknown");
    }

    private static String firstResultToolName(UserConfirmResultEvent event) {
        if (event == null || event.getConfirmResults() == null) {
            return "tool_confirm";
        }
        return event.getConfirmResults().stream()
                .map(item -> item.getToolCall() == null ? null : item.getToolCall().getName())
                .filter(name -> name != null && !name.isBlank())
                .findFirst()
                .orElse("tool_confirm");
    }

    private record Observation(
            String title,
            String toolName,
            Map<String, Object> input,
            Map<String, Object> output) {
    }
}

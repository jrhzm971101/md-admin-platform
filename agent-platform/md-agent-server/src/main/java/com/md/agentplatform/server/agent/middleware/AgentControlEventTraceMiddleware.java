package com.md.agentplatform.server.agent.middleware;

import com.md.agentplatform.model.trace.model.AgentTraceEvent;
import com.md.agentplatform.model.trace.model.AgentTraceRun;
import com.md.agentplatform.server.trace.AgentTraceRegistry;
import io.agentscope.core.agent.Agent;
import io.agentscope.core.agent.RuntimeContext;
import io.agentscope.core.event.AgentEvent;
import io.agentscope.core.event.AllToolsDeniedEvent;
import io.agentscope.core.event.ExceedMaxItersEvent;
import io.agentscope.core.event.ExternalExecutionResultEvent;
import io.agentscope.core.event.RequestStopEvent;
import io.agentscope.core.event.RequireExternalExecutionEvent;
import io.agentscope.core.event.RequireUserConfirmEvent;
import io.agentscope.core.event.SubagentExposedEvent;
import io.agentscope.core.event.UserConfirmResultEvent;
import io.agentscope.core.message.ToolUseBlock;
import io.agentscope.core.middleware.MiddlewareBase;
import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 框架控制/人工确认事件采集中间件。
 *
 * <p>与 {@link AgentRunTraceMiddleware} 分工：
 * 前者负责 Agent / Reasoning / ModelCall / Acting 阶段；
 * 本类只通过框架的 {@code onAgentEvent} 扩展点观察工具确认、拒绝、停止、
 * 达到最大迭代、外部执行和子 Agent 暴露等控制事件，把它们写入同一棵 trace 事件树。
 *
 * <p>所有事件都归属到 AgentRunTraceMiddleware 在 RuntimeContext 上建立的 RunState：
 * 事件带框架的 eventId，按 eventId 去重，避免 Harness 转发子 Agent 事件时父/子中间件重复入库。
 */
@Component
public class AgentControlEventTraceMiddleware implements MiddlewareBase {

    private static final String PHASE_CONTROL_AS_ACTING = AgentTraceEvent.PHASE_ACTING;

    private final AgentTraceRegistry traceRegistry;

    public AgentControlEventTraceMiddleware(AgentTraceRegistry traceRegistry) {
        this.traceRegistry = traceRegistry;
    }

    @Override
    public void onAgentEvent(Agent agent, RuntimeContext ctx, AgentEvent event) {
        if (ctx == null || event == null || traceRegistry == null) {
            return;
        }
        AgentTraceRunState state =
                ctx.get(AgentRunTraceMiddleware.RUN_STATE_KEY);
        if (state == null || state.traceRun() == null) {
            return;
        }
        if (!state.markControlEventSeen(event.getId())) {
            return;
        }
        String title;
        String toolName = null;
        Map<String, Object> input = new LinkedHashMap<>();
        Map<String, Object> output = new LinkedHashMap<>();
        input.put("controlEvent", event.getType().name());
        if (event.getId() != null) input.put("eventId", event.getId());
        if (event.getSource() != null) input.put("source", event.getSource());
        if (event.getExecution() != null) {
            input.put("executionAgentId", event.getExecution().agentId());
            input.put("executionSessionId", event.getExecution().sessionId());
            input.put("executionTurnId", event.getExecution().turnId());
            input.put("executionRunId", event.getExecution().runId());
        }

        if (event instanceof RequireUserConfirmEvent confirm) {
            List<Map<String, Object>> tools = toolSummaries(confirm.getToolCalls());
            title = "等待工具确认 · " + toolNames(confirm.getToolCalls());
            toolName = firstToolName(confirm.getToolCalls(), "tool_confirm");
            input.put("replyId", confirm.getReplyId());
            input.put("tools", tools);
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
        } else if (event instanceof RequestStopEvent) {
            title = "收到停止请求";
        } else if (event instanceof ExceedMaxItersEvent) {
            title = "达到最大迭代次数";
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
            output.put("resultCount", external.getToolResults() == null
                    ? 0 : external.getToolResults().size());
        } else if (event instanceof SubagentExposedEvent) {
            title = "子 Agent 已暴露";
        } else {
            return;
        }

        if (toolName != null) input.put("tool", toolName);
        input.put("agent", agent == null ? null : agent.getName());
        input.put("actionSummary", title);
        long now = System.currentTimeMillis();
        int seq = traceRegistry.beginStage(state.traceRun(), PHASE_CONTROL_AS_ACTING,
                title, now, input);
        if (seq > 0) {
            traceRegistry.endStage(state.traceRun(), seq, 0L, output, null);
        }
    }

    private static List<Map<String, Object>> toolSummaries(List<ToolUseBlock> tools) {
        if (tools == null || tools.isEmpty()) return List.of();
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
        if (event == null || event.getConfirmResults() == null) return "tool_confirm";
        return event.getConfirmResults().stream()
                .map(item -> item.getToolCall() == null ? null : item.getToolCall().getName())
                .filter(name -> name != null && !name.isBlank())
                .findFirst()
                .orElse("tool_confirm");
    }
}

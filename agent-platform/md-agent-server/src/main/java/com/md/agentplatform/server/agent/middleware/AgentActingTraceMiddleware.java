package com.md.agentplatform.server.agent.middleware;

import com.md.agentplatform.model.trace.model.AgentTraceEvent;
import io.agentscope.core.agent.Agent;
import io.agentscope.core.agent.RuntimeContext;
import io.agentscope.core.event.AgentEvent;
import io.agentscope.core.event.ToolResultDataDeltaEvent;
import io.agentscope.core.event.ToolResultEndEvent;
import io.agentscope.core.event.ToolResultStartEvent;
import io.agentscope.core.event.ToolResultTextDeltaEvent;
import io.agentscope.core.message.ToolUseBlock;
import io.agentscope.core.middleware.ActingInput;
import io.agentscope.core.middleware.MiddlewareBase;
import org.springframework.stereotype.Component;
import reactor.core.publisher.Flux;

import java.util.ArrayList;
import java.util.EnumSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Function;

/**
 * Trace 工具 Middleware。
 *
 * <p>所有工具调用都产生真实的 STARTED/COMPLETED 事件；SUMMARY 只压缩成功结果载荷，
 * 不再删除动作，也不再用折叠汇总节点冒充工具事实。
 */
@Component
public class AgentActingTraceMiddleware implements MiddlewareBase {

    private static final String AGENT_SPAWN = "agent_spawn";
    private static final String LOAD_SKILL = "load_skill_through_path";

    private final AgentTraceRuntime runtime;

    public AgentActingTraceMiddleware(AgentTraceRuntime runtime) {
        this.runtime = runtime;
    }

    @Override
    public Set<ExtensionPoint> activePoints() {
        return EnumSet.of(ExtensionPoint.ON_ACTING);
    }

    @Override
    public Flux<AgentEvent> onActing(
            Agent agent, RuntimeContext ctx, ActingInput input,
            Function<ActingInput, Flux<AgentEvent>> next) {
        AgentTraceRunState state = ctx.get(AgentTraceRuntime.RUN_STATE_KEY);
        List<ToolUseBlock> calls = input == null || input.toolCalls() == null
                ? List.of() : input.toolCalls();
        String agentSession = ctx == null ? null : ctx.getSessionId();
        long start = System.currentTimeMillis();

        Map<String, Integer> stageByCallId = new ConcurrentHashMap<>();
        Map<String, String> toolByCallId = new ConcurrentHashMap<>();
        Map<String, Boolean> keyByCallId = new ConcurrentHashMap<>();
        Map<String, String> summaryByCallId = new ConcurrentHashMap<>();
        Map<String, Map<String, Object>> metaByCallId = new ConcurrentHashMap<>();
        Map<String, String> phaseByCallId = new ConcurrentHashMap<>();
        Map<String, AgentTraceRuntime.ToolIdentity> identityByCallId =
                new ConcurrentHashMap<>();
        Map<String, String> skillIdByCallId = new ConcurrentHashMap<>();
        Map<String, String> skillPathByCallId = new ConcurrentHashMap<>();
        Map<String, StringBuilder> textById = new ConcurrentHashMap<>();
        Map<String, List<String>> dataById = new ConcurrentHashMap<>();
        AtomicReference<Set<String>> groupsBefore =
                new AtomicReference<>(activatedGroups(ctx));

        boolean compactProgress = state != null
                && (state.isSubagentForProgress(agent)
                || "harness".equals(runtime.agentKind(agent)));
        boolean summaryTrace = summaryTrace();
        for (ToolUseBlock call : calls) {
            if (call == null || call.getId() == null) {
                continue;
            }
            String callId = call.getId();
            String toolName = call.getName();
            String summary = runtime.toolPayloads().describeAction(call);
            boolean key = AgentToolProgressPolicy.isKeyAction(toolName, summary);
            toolByCallId.put(callId, toolName);
            keyByCallId.put(callId, key);
            if (!summary.isBlank()) {
                summaryByCallId.put(callId, summary);
            }

            Map<String, Object> stageInput =
                    runtime.toolPayloads().callInput(calls, callId);
            stageInput.put("agent", agent.getName());
            stageInput.put("agentSession", agentSession);
            if (!summary.isBlank()) {
                stageInput.put("actionSummary", summary);
            }
            String phase;
            String title;
            if (AGENT_SPAWN.equals(toolName)) {
                phase = AgentTraceEvent.PHASE_SUBAGENT;
                String target = TraceToolPayloads.argText(call, "agent_id");
                String label = TraceToolPayloads.argText(call, "label");
                stageInput.put("targetAgent", target);
                stageInput.put("label", label);
                title = runtime.toolPayloads().subagentTitle(target, label);
            } else if (LOAD_SKILL.equals(toolName)) {
                phase = AgentTraceEvent.PHASE_ACTING;
                String skillId = TraceToolPayloads.argText(call, "skillId");
                String path = TraceToolPayloads.argText(call, "path");
                stageInput.put("skillId", skillId);
                stageInput.put("skillPath", path);
                skillIdByCallId.put(callId, skillId);
                skillPathByCallId.put(callId, path);
                title = "Skill 资源读取 · "
                        + (skillId == null ? "未知 Skill" : skillId);
            } else {
                phase = AgentTraceEvent.PHASE_ACTING;
                title = "工具调用 · " + toolName + " · " + agent.getName();
            }
            Map<String, Object> metadata = TraceEventMetadata.stage(
                    agent.getName(), agentSession, callId, summary, key);
            metaByCallId.put(callId, metadata);
            identityByCallId.put(
                    callId, runtime.telemetry().toolIdentity(
                            agent.getName(), toolName, stageInput));
            int stageSeq = runtime.traceRegistry().beginStage(
                    state == null ? null : state.traceRun,
                    phase,
                    title,
                    start,
                    stageInput,
                    metadata);
            if (stageSeq > 0) {
                stageByCallId.put(callId, stageSeq);
                phaseByCallId.put(callId, phase);
            }
            boolean child = state != null && state.isSubagentForProgress(agent);
            if (child && !AgentTraceEvent.PHASE_SUBAGENT.equals(phase)
                    && !summary.isBlank() && (!compactProgress || key)) {
                runtime.telemetry().publishChildProgress(
                        state, agent, state.currentIteration(agent.getName()),
                        "tool", toolName, summary, "running");
            }
            if (state != null && !child && !summary.isBlank()
                    && (!compactProgress || key)) {
                runtime.telemetry().publishToolAction(
                        state, callId, toolName, summary, "start", "RUNNING",
                        AgentTraceEvent.PHASE_SUBAGENT.equals(phase)
                                ? "subagent" : "tool");
            }
        }

        return Flux.defer(() -> {
                    runtime.telemetry().captureCodeReviewBaseline(agent, ctx, state);
                    return next.apply(input);
                })
                .doOnNext(event -> {
                    if (event instanceof ToolResultStartEvent started) {
                        textById.computeIfAbsent(
                                started.getToolCallId(), ignored -> new StringBuilder());
                    } else if (event instanceof ToolResultTextDeltaEvent delta
                            && delta.getDelta() != null) {
                        textById.computeIfAbsent(
                                delta.getToolCallId(), ignored -> new StringBuilder())
                                .append(delta.getDelta());
                    } else if (event instanceof ToolResultDataDeltaEvent delta
                            && delta.getData() != null) {
                        dataById.computeIfAbsent(
                                        delta.getToolCallId(), ignored -> new ArrayList<>())
                                .add(delta.getData().getClass().getSimpleName());
                    } else if (event instanceof ToolResultEndEvent end) {
                        completeTool(
                                state,
                                agent,
                                ctx,
                                end,
                                start,
                                stageByCallId,
                                toolByCallId,
                                keyByCallId,
                                summaryByCallId,
                                metaByCallId,
                                phaseByCallId,
                                identityByCallId,
                                skillIdByCallId,
                                skillPathByCallId,
                                textById,
                                dataById,
                                groupsBefore,
                                compactProgress,
                                summaryTrace);
                    }
                });
    }

    private void completeTool(
            AgentTraceRunState state,
            Agent agent,
            RuntimeContext ctx,
            ToolResultEndEvent end,
            long batchStart,
            Map<String, Integer> stageByCallId,
            Map<String, String> toolByCallId,
            Map<String, Boolean> keyByCallId,
            Map<String, String> summaryByCallId,
            Map<String, Map<String, Object>> metaByCallId,
            Map<String, String> phaseByCallId,
            Map<String, AgentTraceRuntime.ToolIdentity> identityByCallId,
            Map<String, String> skillIdByCallId,
            Map<String, String> skillPathByCallId,
            Map<String, StringBuilder> textById,
            Map<String, List<String>> dataById,
            AtomicReference<Set<String>> groupsBefore,
            boolean compactProgress,
            boolean summaryTrace) {
        String callId = end.getToolCallId();
        String toolName = toolByCallId.get(callId);
        String text = TraceToolPayloads.decodeToolText(
                textById.getOrDefault(callId, new StringBuilder()).toString());
        String resultState = end.getState() == null
                ? "UNKNOWN" : end.getState().name();
        if (TraceToolPayloads.hasBusinessError(text)) {
            resultState = "BUSINESS_ERROR";
        }
        boolean failed = !"SUCCESS".equalsIgnoreCase(resultState);
        boolean key = keyByCallId.getOrDefault(callId, false);
        String summary = summaryByCallId.getOrDefault(callId, "");
        boolean child = state != null && state.isSubagentForProgress(agent);
        boolean dispatch = AgentTraceEvent.PHASE_SUBAGENT.equals(
                phaseByCallId.get(callId));

        if (child && !dispatch && (!compactProgress || key || failed)) {
            runtime.telemetry().publishChildProgress(
                    state, agent, state.currentIteration(agent.getName()),
                    "tool", toolName, summary, resultState);
        }
        if (state != null && !child && compactProgress && !summary.isBlank()
                && (key || failed)) {
            runtime.telemetry().publishToolAction(
                    state, callId, toolName, summary, "end",
                    failed ? "ERROR" : "SUCCESS", dispatch ? "subagent" : "tool");
        }

        long cost = System.currentTimeMillis() - batchStart;
        if (state != null) {
            runtime.telemetry().recordToolCall(
                    state, agent.getName(), callId, toolName,
                    identityByCallId.get(callId), cost, resultState);
        }
        Map<String, Object> output = runtime.toolPayloads().resultOutput(
                end, text, dataById.getOrDefault(callId, List.of()));
        if (LOAD_SKILL.equals(toolName)) {
            Set<String> after = activatedGroups(ctx);
            Set<String> before = groupsBefore.getAndSet(after);
            runtime.skillActivation().enrich(
                    output, agent.getName(), skillIdByCallId.get(callId),
                    skillPathByCallId.get(callId), before, after, resultState);
        }
        if (dispatch) {
            enrichSubagentOutput(output, text, state);
        }
        if (summaryTrace && !key && !failed && !LOAD_SKILL.equals(toolName)) {
            output = compactResult(output);
        }
        Integer stageSeq = stageByCallId.get(callId);
        if (state != null && stageSeq != null && stageSeq > 0) {
            Map<String, Object> metadata = TraceEventMetadata.copyWithKey(
                    metaByCallId.get(callId), key || failed);
            runtime.traceRegistry().endStage(
                    state.traceRun, stageSeq, cost, output,
                    failed ? resultState : null, metadata);
        }
        textById.remove(callId);
        dataById.remove(callId);
    }

    private static void enrichSubagentOutput(
            Map<String, Object> output, String text, AgentTraceRunState state) {
        String dispatchStatus = TraceToolPayloads.lineValue(text, "status");
        String taskId = TraceToolPayloads.lineValue(text, "task_id");
        String childSession = TraceToolPayloads.lineValue(text, "session_id");
        output.put("dispatchStatus", dispatchStatus);
        if (taskId != null) output.put("taskId", taskId);
        if (childSession != null) output.put("childSession", childSession);
        if (state != null) {
            state.rememberAsyncTask(childSession, taskId);
        }
    }

    private static Map<String, Object> compactResult(Map<String, Object> full) {
        Map<String, Object> compact = new LinkedHashMap<>();
        compact.put("state", full.get("state"));
        compact.put("resultLength", full.get("resultLength"));
        for (String key : List.of("dispatchStatus", "taskId", "childSession")) {
            if (full.get(key) != null) compact.put(key, full.get(key));
        }
        return compact;
    }

    private boolean summaryTrace() {
        if (runtime.runtimeProperties() == null
                || runtime.runtimeProperties().getTrace() == null) {
            return false;
        }
        String mode = runtime.runtimeProperties().getTrace().getToolDetailMode();
        return mode != null && "SUMMARY".equalsIgnoreCase(mode.trim());
    }

    private static Set<String> activatedGroups(RuntimeContext ctx) {
        if (ctx == null || ctx.getAgentState() == null
                || ctx.getAgentState().getToolContext() == null) {
            return Set.of();
        }
        return new LinkedHashSet<>(
                ctx.getAgentState().getToolContext().getActivatedGroups());
    }
}

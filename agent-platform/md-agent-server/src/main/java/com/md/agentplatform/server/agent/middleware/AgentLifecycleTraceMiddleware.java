package com.md.agentplatform.server.agent.middleware;

import com.md.admin.common.core.web.RequestIdentity;
import com.md.agentplatform.model.trace.model.AgentTraceErrorCode;
import com.md.agentplatform.model.trace.model.AgentTraceRun;
import com.md.agentplatform.server.agent.SubagentRunTracker;
import com.md.agentplatform.server.trace.AgentTraceRegistry;
import io.agentscope.core.agent.Agent;
import io.agentscope.core.agent.RuntimeContext;
import io.agentscope.core.event.AgentEvent;
import io.agentscope.core.event.AgentResultEvent;
import io.agentscope.core.event.TextBlockDeltaEvent;
import io.agentscope.core.message.GenerateReason;
import io.agentscope.core.message.Msg;
import io.agentscope.core.middleware.AgentInput;
import io.agentscope.core.middleware.MiddlewareBase;
import org.slf4j.MDC;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;
import reactor.core.publisher.SignalType;

import java.util.EnumSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Function;

/** Trace 生命周期 Middleware：run 归属、系统提示词与终态收口。 */
@Component
public class AgentLifecycleTraceMiddleware implements MiddlewareBase {

    private final AgentTraceRuntime runtime;
    private final SubagentRunTracker subagentRunTracker;

    AgentLifecycleTraceMiddleware(AgentTraceRuntime runtime) {
        this(runtime, null);
    }

    @Autowired
    public AgentLifecycleTraceMiddleware(
            AgentTraceRuntime runtime, SubagentRunTracker subagentRunTracker) {
        this.runtime = runtime;
        this.subagentRunTracker = subagentRunTracker;
    }

    @Override
    public Set<ExtensionPoint> activePoints() {
        return EnumSet.of(ExtensionPoint.ON_AGENT, ExtensionPoint.ON_SYSTEM_PROMPT);
    }

    @Override
    public Flux<AgentEvent> onAgent(
            Agent agent, RuntimeContext ctx, AgentInput input,
            Function<AgentInput, Flux<AgentEvent>> next) {
        List<Msg> inMsgs = input == null || input.msgs() == null ? List.of() : input.msgs();
        AgentTraceRunState existing = ctx.get(AgentTraceRuntime.RUN_STATE_KEY);
        boolean continuation = Boolean.TRUE.equals(
                ctx.get(SubagentRunTracker.CONTINUATION_ATTR));
        if (continuation) {
            ctx.put(SubagentRunTracker.CONTINUATION_ATTR, Boolean.FALSE);
        }
        boolean reuseOpenTrace = continuation && existing != null && !existing.finished.get();
        boolean owner = existing == null || existing.finished.get() || reuseOpenTrace;
        String parentRunId = existing == null
                ? (subagentRunTracker != null
                        && subagentRunTracker.isChildContext(ctx)
                        ? subagentRunTracker.parentRunId(ctx) : null)
                : existing.traceRun.getRunId();
        String asyncTaskId = existing == null ? null : existing.asyncTaskOf(ctx.getSessionId());
        String suggestedRunId = existing == null ? AgentTraceRegistry.peekRunId(ctx) : null;
        AgentTraceRun preRegistered = existing == null
                ? AgentTraceRegistry.peekTraceRun(ctx) : null;
        AgentTraceRegistry registry = runtime.traceRegistry();
        AgentTraceRun traceRun = reuseOpenTrace
                ? existing.traceRun
                : owner
                ? chooseOrStartRun(
                        registry, agent, ctx, inMsgs, suggestedRunId,
                        preRegistered, parentRunId, asyncTaskId)
                : null;
        AgentTraceRunState state = reuseOpenTrace
                ? existing
                : owner
                ? new AgentTraceRunState(
                        traceRun,
                        existing == null
                                && suggestedRunId != null
                                && traceRun != null
                                && !suggestedRunId.equals(traceRun.getRunId())
                                ? suggestedRunId : null)
                : existing;
        if (owner) {
            ctx.put(AgentTraceRuntime.RUN_STATE_KEY, state);
        }

        StringBuilder result = new StringBuilder();
        AtomicReference<Throwable> failure = new AtomicReference<>();
        AtomicReference<GenerateReason> resultReason = new AtomicReference<>();
        return Flux.defer(() -> {
                    if (owner) {
                        MDC.put(RequestIdentity.RUN_MDC_KEY, state.traceRun.getRunId());
                        MDC.put(RequestIdentity.AGENT_MDC_KEY, agent.getName());
                    }
                    runtime.telemetry().recordResourceLoads(agent.getName(), state);
                    return next.apply(input);
                })
                .doOnNext(event -> {
                    state.eventCounts.merge(event.getType().name(), 1, Integer::sum);
                    collectResultText(event, result);
                    if (event instanceof AgentResultEvent resultEvent
                            && (resultEvent.getSource() == null
                            || resultEvent.getSource().isBlank())
                            && resultEvent.getResult() != null) {
                        resultReason.set(resultEvent.getResult().getGenerateReason());
                    }
                })
                .doOnError(failure::set)
                .doFinally(signal -> {
                    if (owner) {
                        // PERMISSION_ASKING 表示本轮主动暂停，不是成功终态。保留 RUNNING，
                        // 审批通过后复用同一 runId 继续写事件，避免链路提前显示 SUCCESS。
                        boolean waitingForConfirmation =
                                resultReason.get() == GenerateReason.PERMISSION_ASKING
                                        && failure.get() == null
                                        && signal == SignalType.ON_COMPLETE;
                        boolean waitingForChildren = failure.get() == null
                                && signal == SignalType.ON_COMPLETE
                                && subagentRunTracker != null
                                && !subagentRunTracker.isChildContext(ctx)
                                && subagentRunTracker.hasPendingForParent(
                                        state.traceRun.getRunId());
                        if (!waitingForConfirmation && !waitingForChildren) {
                            finishRun(state, result.toString(), failure.get(), signal);
                        }
                        MDC.remove(RequestIdentity.RUN_MDC_KEY);
                        MDC.remove(RequestIdentity.AGENT_MDC_KEY);
                    }
                });
    }

    private AgentTraceRun chooseOrStartRun(
            AgentTraceRegistry registry,
            Agent agent,
            RuntimeContext ctx,
            List<Msg> messages,
            String suggestedRunId,
            AgentTraceRun preRegistered,
            String parentRunId,
            String asyncTaskId) {
        boolean reusable = preRegistered != null
                && (suggestedRunId == null || suggestedRunId.equals(preRegistered.getRunId()))
                && agent.getName().equals(preRegistered.getAgentName());
        if (reusable) {
            return preRegistered;
        }
        return registry.start(
                agent.getName(),
                runtime.agentKind(agent),
                ctx.getSessionId(),
                ctx.getUserId(),
                runtime.payloadFormatter().describeMessages(messages),
                suggestedRunId,
                AgentTraceRegistry.peekSource(ctx),
                AgentTraceRegistry.peekWorkflowRunId(ctx),
                AgentTraceRegistry.peekWorkflowNodeKey(ctx),
                parentRunId,
                asyncTaskId);
    }

    @Override
    public Mono<String> onSystemPrompt(Agent agent, RuntimeContext ctx, String systemPrompt) {
        AgentTraceRunState state = ctx.get(AgentTraceRuntime.RUN_STATE_KEY);
        if (state != null && state.isRootAgent(agent)) {
            runtime.traceRegistry().systemPrompt(
                    state.traceRun,
                    runtime.payloadFormatter().digestText(systemPrompt));
        }
        return Mono.just(systemPrompt);
    }

    private static void collectResultText(AgentEvent event, StringBuilder sink) {
        if (event instanceof TextBlockDeltaEvent delta && delta.getDelta() != null) {
            sink.append(delta.getDelta());
            return;
        }
        if (event instanceof AgentResultEvent resultEvent
                && resultEvent.getResult() != null
                && resultEvent.getResult().getTextContent() != null) {
            sink.setLength(0);
            sink.append(resultEvent.getResult().getTextContent());
        }
    }

    private void finishRun(
            AgentTraceRunState state,
            String result,
            Throwable failure,
            SignalType signal) {
        if (!state.finished.compareAndSet(false, true)) {
            return;
        }
        String error = failure == null
                ? null : failure.getClass().getSimpleName() + ": " + failure.getMessage();
        TerminalOutcome terminal = classifyTerminal(failure, signal);
        Map<String, Object> output = new LinkedHashMap<>();
        output.put("result", runtime.payloadFormatter().digestText(result));
        output.put("signal", signal.name());
        output.put("status", terminal.status());
        if (terminal.errorCode() != null) {
            output.put("errorCode", terminal.errorCode());
        }
        output.put("iterations", state.totalIterations());
        output.put("inputTokens", state.inputTokens.get());
        output.put("outputTokens", state.outputTokens.get());
        output.put("cachedTokens", state.cachedTokens.get());
        output.put("eventCounts", new LinkedHashMap<>(state.eventCounts));
        runtime.traceRegistry().finish(
                state.traceRun,
                terminal.status(),
                (int) state.inputTokens.get(),
                (int) state.outputTokens.get(),
                (int) state.cachedTokens.get(),
                error,
                terminal.errorCode(),
                output);
    }

    private static TerminalOutcome classifyTerminal(Throwable failure, SignalType signal) {
        if (signal == SignalType.CANCEL) {
            return new TerminalOutcome(
                    AgentTraceRun.STATUS_CANCELLED,
                    AgentTraceErrorCode.USER_CANCELLED.name());
        }
        if (failure == null) {
            return new TerminalOutcome(AgentTraceRun.STATUS_SUCCESS, null);
        }
        if (hasCauseType(failure, "cancellation")) {
            return new TerminalOutcome(
                    AgentTraceRun.STATUS_CANCELLED,
                    AgentTraceErrorCode.USER_CANCELLED.name());
        }
        Throwable current = failure;
        while (current != null) {
            if (current instanceof ReactContextOverflowException) {
                return new TerminalOutcome(
                        AgentTraceRun.STATUS_FAILED,
                        AgentTraceErrorCode.CONTEXT_OVERFLOW.name());
            }
            current = current.getCause();
        }
        if (hasCauseText(failure, "context_length_exceeded", "maximum context",
                "token limit", "too many tokens")) {
            return new TerminalOutcome(
                    AgentTraceRun.STATUS_FAILED,
                    AgentTraceErrorCode.CONTEXT_OVERFLOW.name());
        }
        if (hasCauseType(failure, "timeout") || hasCauseText(failure,
                "timed out", "timeout", "deadline exceeded")) {
            return new TerminalOutcome(
                    AgentTraceRun.STATUS_TIMEOUT,
                    AgentTraceErrorCode.RUN_TIMEOUT.name());
        }
        if (hasCauseText(failure, "rate limit", "too many requests", "http 429",
                "throttled", "throttling")) {
            return new TerminalOutcome(
                    AgentTraceRun.STATUS_REJECTED,
                    AgentTraceErrorCode.RATE_LIMITED.name());
        }
        if (hasCauseText(failure, "quota", "budget exhausted", "budget exceeded")) {
            return new TerminalOutcome(
                    AgentTraceRun.STATUS_REJECTED,
                    AgentTraceErrorCode.QUOTA_EXCEEDED.name());
        }
        return new TerminalOutcome(
                AgentTraceRun.STATUS_FAILED,
                AgentTraceErrorCode.INTERNAL_ERROR.name());
    }

    private static boolean hasCauseType(Throwable failure, String typeText) {
        Throwable current = failure;
        while (current != null) {
            if (current.getClass().getSimpleName().toLowerCase(java.util.Locale.ROOT)
                    .contains(typeText)) {
                return true;
            }
            current = current.getCause();
        }
        return false;
    }

    private static boolean hasCauseText(Throwable failure, String... needles) {
        Throwable current = failure;
        while (current != null) {
            String message = current.getMessage();
            if (message != null) {
                String lower = message.toLowerCase(java.util.Locale.ROOT);
                for (String needle : needles) {
                    if (lower.contains(needle)) {
                        return true;
                    }
                }
            }
            current = current.getCause();
        }
        return false;
    }

    private record TerminalOutcome(String status, String errorCode) {
    }
}

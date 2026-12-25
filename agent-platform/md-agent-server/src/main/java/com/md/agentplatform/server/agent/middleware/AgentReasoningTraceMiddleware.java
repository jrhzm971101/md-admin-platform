package com.md.agentplatform.server.agent.middleware;

import com.md.agentplatform.model.trace.model.AgentTraceEvent;
import com.md.agentplatform.server.model.ModelIdentity;
import io.agentscope.core.agent.Agent;
import io.agentscope.core.agent.RuntimeContext;
import io.agentscope.core.event.AgentEvent;
import io.agentscope.core.event.ModelCallEndEvent;
import io.agentscope.core.event.TextBlockDeltaEvent;
import io.agentscope.core.event.ThinkingBlockDeltaEvent;
import io.agentscope.core.event.ToolCallStartEvent;
import io.agentscope.core.message.Msg;
import io.agentscope.core.middleware.MiddlewareBase;
import io.agentscope.core.middleware.ModelCallInput;
import io.agentscope.core.middleware.ReasoningInput;
import io.agentscope.core.model.ChatUsage;
import io.agentscope.core.model.ToolSchema;
import io.agentscope.harness.agent.memory.compaction.TokenCounterUtil;
import org.springframework.stereotype.Component;
import reactor.core.publisher.Flux;

import java.util.ArrayList;
import java.util.EnumSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Function;

/** Trace 推理 Middleware：Reasoning 摘要与 ModelCall 用量折叠。 */
@Component
public class AgentReasoningTraceMiddleware implements MiddlewareBase {

    private final AgentTraceRuntime runtime;

    public AgentReasoningTraceMiddleware(AgentTraceRuntime runtime) {
        this.runtime = runtime;
    }

    @Override
    public Set<ExtensionPoint> activePoints() {
        return EnumSet.of(ExtensionPoint.ON_REASONING, ExtensionPoint.ON_MODEL_CALL);
    }

    @Override
    public Flux<AgentEvent> onReasoning(
            Agent agent, RuntimeContext ctx, ReasoningInput input,
            Function<ReasoningInput, Flux<AgentEvent>> next) {
        ContextTelemetry.clear(ctx, agent.getName());
        AgentTraceRunState state = ctx.get(AgentTraceRuntime.RUN_STATE_KEY);
        int iteration = state == null ? -1 : state.nextIteration(agent.getName());
        List<Msg> messages = input == null || input.messages() == null
                ? List.of() : input.messages();
        List<ToolSchema> tools = input == null || input.tools() == null
                ? List.of() : input.tools();
        int estimatedTokens = TokenCounterUtil.calculateToken(messages);

        String sessionId = ctx == null ? null : ctx.getSessionId();
        Map<String, Object> stageInput = new LinkedHashMap<>();
        stageInput.put("iteration", iteration);
        stageInput.put("agent", agent.getName());
        stageInput.put("agentSession", sessionId);
        stageInput.put("messageCount", messages.size());
        stageInput.put("toolCount", tools.size());
        stageInput.put("visibleTools", TracePayloadFormatter.toolNames(tools));
        stageInput.put("options", TracePayloadFormatter.describeOptions(
                input == null ? null : input.options()));
        List<String> reminders = runtime.payloadFormatter().syntheticReminderKinds(messages);
        if (!reminders.isEmpty()) {
            stageInput.put("syntheticReminders", reminders);
        }
        Map<String, Object> metadata = TraceEventMetadata.stage(
                agent.getName(), sessionId, null, null, false);
        long start = System.currentTimeMillis();
        int stageSeq = runtime.traceRegistry().beginStage(
                state == null ? null : state.traceRun,
                AgentTraceEvent.PHASE_REASONING,
                "模型步骤 #" + iteration + " · " + agent.getName(),
                start,
                stageInput,
                metadata);

        StringBuilder text = new StringBuilder();
        StringBuilder thinking = new StringBuilder();
        List<String> plannedTools = new ArrayList<>();
        AtomicReference<Throwable> failure = new AtomicReference<>();
        return next.apply(input)
                .doOnNext(event -> {
                    if (event instanceof TextBlockDeltaEvent delta
                            && delta.getDelta() != null) {
                        text.append(delta.getDelta());
                    } else if (event instanceof ThinkingBlockDeltaEvent delta
                            && delta.getDelta() != null) {
                        thinking.append(delta.getDelta());
                    } else if (event instanceof ToolCallStartEvent toolCall) {
                        plannedTools.add(toolCall.getToolCallName()
                                + "#" + TracePayloadFormatter.shortId(toolCall.getToolCallId()));
                    }
                })
                .doOnError(failure::set)
                .doFinally(signal -> {
                    Map<String, Object> output = new LinkedHashMap<>();
                    output.put("text", runtime.payloadFormatter().digestText(text.toString()));
                    output.put("thinking",
                            runtime.payloadFormatter().digestText(thinking.toString()));
                    output.put("plannedTools", plannedTools);
                    if (state != null) {
                        AgentTraceRunState.ModelCallFold fold =
                                state.claimFold(agent.getName());
                        if (fold != null) {
                            output.put("model", fold.model());
                            output.put("inputTokens", fold.inputTokens());
                            output.put("outputTokens", fold.outputTokens());
                            output.put("cachedTokens", fold.cachedTokens());
                            output.put("totalTokens",
                                    fold.inputTokens() + fold.outputTokens());
                        }
                    }
                    AgentTraceCatalog.ContextPolicy policy =
                            runtime.catalog().contextPolicy(agent.getName());
                    if (policy != null) {
                        output.put("contextPolicyMode", policy.mode());
                        if (policy.maxContextTokens() != null) {
                            output.put("contextBudgetTokens", policy.maxContextTokens());
                        }
                        if (policy.memoryFlushMode() != null) {
                            output.put("contextMemoryFlushMode", policy.memoryFlushMode());
                        }
                        if (policy.memoryFlushIntervalMs() != null) {
                            output.put(
                                    "contextMemoryFlushIntervalMs",
                                    policy.memoryFlushIntervalMs());
                        }
                    }
                    Map<String, Object> telemetry = ContextTelemetry.read(ctx, agent.getName());
                    if (!telemetry.isEmpty()) {
                        output.putAll(telemetry);
                    }
                    output.putIfAbsent("contextSource", "estimate");
                    output.putIfAbsent("contextTokensBefore", estimatedTokens);
                    output.putIfAbsent("contextTokensAfter", estimatedTokens);
                    Throwable error = failure.get();
                    runtime.traceRegistry().endStage(
                            state == null ? null : state.traceRun,
                            stageSeq,
                            System.currentTimeMillis() - start,
                            output,
                            error == null ? null
                                    : error.getClass().getSimpleName() + ": " + error.getMessage(),
                            metadata);
                });
    }

    @Override
    public Flux<AgentEvent> onModelCall(
            Agent agent, RuntimeContext ctx, ModelCallInput input,
            Function<ModelCallInput, Flux<AgentEvent>> next) {
        AgentTraceRunState state = ctx.get(AgentTraceRuntime.RUN_STATE_KEY);
        String model = input == null || input.model() == null
                ? "-" : input.model().getModelName();
        String modelKey = null;
        String provider = null;
        if (input != null && input.model() instanceof ModelIdentity identity) {
            modelKey = identity.modelKey();
            provider = identity.provider();
        }
        String resolvedModelKey = modelKey;
        String resolvedProvider = provider;
        long startedAt = System.currentTimeMillis();
        AtomicBoolean factRecorded = new AtomicBoolean();
        return next.apply(input)
                .doOnNext(event -> {
                    if (!(event instanceof ModelCallEndEvent end)) {
                        return;
                    }
                    ChatUsage usage = end.getUsage();
                    if (state != null && usage != null) {
                        state.inputTokens.addAndGet(usage.getInputTokens());
                        state.outputTokens.addAndGet(usage.getOutputTokens());
                        state.cachedTokens.addAndGet(usage.getCachedTokens());
                        state.foldFor(agent.getName()).record(model, usage);
                    }
                    if (state != null && usage != null
                            && factRecorded.compareAndSet(false, true)) {
                        runtime.telemetry().recordModelCall(
                                state,
                                agent,
                                resolvedModelKey,
                                resolvedProvider,
                                model,
                                usage,
                                System.currentTimeMillis() - startedAt,
                                "SUCCESS",
                                null,
                                end.getId(),
                                TraceTelemetryRecorder.reasonOf(end));
                    }
                })
                .doOnError(error -> {
                    if (state != null && factRecorded.compareAndSet(false, true)) {
                        runtime.telemetry().recordModelCall(
                                state,
                                agent,
                                resolvedModelKey,
                                resolvedProvider,
                                model,
                                null,
                                System.currentTimeMillis() - startedAt,
                                "ERROR",
                                error.getClass().getSimpleName(),
                                null,
                                null);
                    }
                });
    }
}

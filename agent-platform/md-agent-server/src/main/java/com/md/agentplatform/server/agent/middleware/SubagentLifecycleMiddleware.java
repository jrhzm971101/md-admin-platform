package com.md.agentplatform.server.agent.middleware;

import com.md.agentplatform.model.chat.model.ApprovalMode;
import com.md.agentplatform.server.agent.SubagentRunTracker;
import com.md.agentplatform.server.agent.SubagentRunTracker.ChildStatus;
import com.md.agentplatform.server.chat.ApprovalPolicyResolver;
import com.md.agentplatform.server.chat.PendingConfirmation;
import com.md.agentplatform.server.chat.PendingConfirmationStore;
import com.md.agentplatform.server.trace.AgentTraceRegistry;
import io.agentscope.core.agent.Agent;
import io.agentscope.core.agent.RuntimeContext;
import io.agentscope.core.event.AgentEvent;
import io.agentscope.core.event.AgentResultEvent;
import io.agentscope.core.event.RequestStopEvent;
import io.agentscope.core.event.RequireUserConfirmEvent;
import io.agentscope.core.event.ToolResultEndEvent;
import io.agentscope.core.event.ToolResultTextDeltaEvent;
import io.agentscope.core.message.GenerateReason;
import io.agentscope.core.message.Msg;
import io.agentscope.core.middleware.AgentInput;
import io.agentscope.core.middleware.MiddlewareBase;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;
import reactor.core.publisher.Flux;
import reactor.core.publisher.SignalType;

import java.util.EnumSet;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Function;

/**
 * 平台托管的子 Agent 生命周期接线。
 *
 * <p>框架的本地任务仓库只有 RUNNING/COMPLETED 等状态，不能表达“子 Agent 正在等用户确认”。
 * 这个中间件直接观察框架原始事件：
 *
 * <ul>
 *   <li>父 Agent 的 {@code agent_spawn} 结果：登记后台 taskId / childSession；</li>
 *   <li>子 Agent 的 {@code RequireUserConfirmEvent}：幂等创建全局确认单并标 WAITING_APPROVAL；</li>
 *   <li>子 Agent 最终结果：写回 {@link SubagentRunTracker}，唤醒等待中的父 run。</li>
 * </ul>
 *
 * <p>它不暂停父 Agent；父流程只有在准备输出最终结果时才由外层屏障检查活跃子任务。
 */
@Component
public class SubagentLifecycleMiddleware implements MiddlewareBase {

    private static final Logger log = LoggerFactory.getLogger(SubagentLifecycleMiddleware.class);
    private static final Set<String> ASYNC_DISPATCH_STATUSES =
            Set.of("accepted", "timeout_promoted");

    private final SubagentRunTracker tracker;
    private final PendingConfirmationStore confirmationStore;
    private final ApprovalPolicyResolver approvalPolicyResolver;

    public SubagentLifecycleMiddleware(
            SubagentRunTracker tracker,
            PendingConfirmationStore confirmationStore,
            ApprovalPolicyResolver approvalPolicyResolver) {
        this.tracker = tracker;
        this.confirmationStore = confirmationStore;
        this.approvalPolicyResolver = approvalPolicyResolver;
    }

    @Override
    public Set<ExtensionPoint> activePoints() {
        return EnumSet.of(ExtensionPoint.ON_AGENT);
    }

    @Override
    public Flux<AgentEvent> onAgent(
            Agent agent,
            RuntimeContext ctx,
            AgentInput input,
            Function<AgentInput, Flux<AgentEvent>> next) {
        if (tracker == null || ctx == null) {
            return next.apply(input);
        }
        log.debug("[SubagentLifecycle] enter agent={} session={} rootRun={} child={}",
                agent == null ? null : agent.getName(),
                ctx.getSessionId(),
                tracker.parentRunId(ctx),
                tracker.isChildContext(ctx));
        Flux<AgentEvent> source = next.apply(input);
        return tracker.isChildContext(ctx)
                ? observeChild(agent, ctx, input, source)
                : observeParentDispatches(agent, ctx, source);
    }

    private Flux<AgentEvent> observeParentDispatches(
            Agent agent, RuntimeContext ctx, Flux<AgentEvent> source) {
        String parentRunId = tracker.parentRunId(ctx);
        if (parentRunId == null || parentRunId.isBlank()) {
            return source;
        }
        Map<String, StringBuilder> textByCall = new ConcurrentHashMap<>();
        return source.doOnNext(event -> {
            if (event instanceof ToolResultTextDeltaEvent delta
                    && delta.getToolCallId() != null && delta.getDelta() != null) {
                textByCall.computeIfAbsent(
                                delta.getToolCallId(), ignored -> new StringBuilder())
                        .append(delta.getDelta());
                return;
            }
            if (!(event instanceof ToolResultEndEvent end)) {
                return;
            }
            String toolName = end.getToolCallName();
            StringBuilder delta = textByCall.remove(end.getToolCallId());
            String text = TraceToolPayloads.decodeToolText(
                    delta == null ? "" : delta.toString());
            if ("task_output".equals(toolName) || "wait_async_results".equals(toolName)) {
                Set<String> consumed = tracker.outcomes(parentRunId).stream()
                        .filter(outcome -> outcome.taskId() != null
                                && text.contains(outcome.taskId()))
                        .map(outcome -> outcome.sessionId())
                        .collect(java.util.stream.Collectors.toSet());
                tracker.acknowledge(parentRunId, consumed);
                return;
            }
            if (!"agent_spawn".equals(toolName) && !"agent_send".equals(toolName)) {
                return;
            }
            String status = TraceToolPayloads.lineValue(text, "status");
            String childSession = TraceToolPayloads.lineValue(text, "session_id");
            String taskId = TraceToolPayloads.lineValue(text, "task_id");
            String childAgent = TraceToolPayloads.lineValue(text, "agent_id");
            if ("ok".equals(status) && childSession != null && !childSession.isBlank()) {
                // 同步派发把 reply 内联返回给父模型，父模型已经消费了该结果；
                // 若子会话实际因 Ask 暂停，它仍不是终态，不会因此被错误收口。
                tracker.acknowledge(parentRunId, Set.of(childSession));
                return;
            }
            if (status == null || status.isBlank()
                    || !ASYNC_DISPATCH_STATUSES.contains(status)
                    || childSession == null || childSession.isBlank()) {
                return;
            }
            tracker.markDispatched(parentRunId, childSession, childAgent, taskId);
            log.info(
                    "[SubagentLifecycle] 已登记后台子任务 parentRun={} child={} session={} task={}",
                    parentRunId, childAgent, childSession, taskId);
        });
    }

    private Flux<AgentEvent> observeChild(
            Agent agent, RuntimeContext ctx, AgentInput input, Flux<AgentEvent> source) {
        String parentRunId = tracker.parentRunId(ctx);
        String childSession = ctx.getSessionId();
        if (parentRunId == null || parentRunId.isBlank()) {
            return source;
        }
        /*
         * 父 Agent 在子 Agent 已停到 ASKING 后可能继续 agent_send/task_output。
         * 框架会为这类辅助调用再进一次子 Agent，但它既没有 ConfirmResult，也不会重新发出
         * RequireUserConfirmEvent，最后会直接返回 "Agent is paused..."。如果这里按普通调用
         * 重置为 RUNNING 并在结束时记 SUCCESS，父屏障就会误以为子任务已结束。
         *
         * 只有带有确认恢复元数据的调用才是真正的审批恢复；其他调用不得改变等待态。
         */
        boolean approvalResume = isApprovalResume(input);
        if (tracker.isWaiting(parentRunId, childSession) && !approvalResume) {
            log.debug(
                    "[SubagentLifecycle] 子 Agent 仍在等待确认，忽略辅助调用 parentRun={} child={} session={}",
                    parentRunId, agent == null ? null : agent.getName(), childSession);
            return source;
        }
        String childAgent = agent == null ? null : agent.getName();
        String executionRunId = AgentTraceRegistry.peekRunId(ctx);
        if (parentRunId.equals(executionRunId)) {
            executionRunId = null;
        }
        tracker.markRunning(parentRunId, childSession, childAgent, executionRunId);
        log.info(
                "[SubagentLifecycle] 子 Agent 开始 parentRun={} child={} session={}",
                parentRunId, childAgent, childSession);

        StringBuilder result = new StringBuilder();
        AtomicReference<Throwable> failure = new AtomicReference<>();
        AtomicReference<GenerateReason> reason = new AtomicReference<>();
        AtomicBoolean waitingConfirmation = new AtomicBoolean();

        return source.doOnNext(event -> {
            if (forwarded(event)) {
                return;
            }
            if (event instanceof RequireUserConfirmEvent confirm) {
                waitingConfirmation.set(true);
                PendingConfirmation pending = getOrCreateChildConfirmation(
                        ctx, childAgent, childSession, parentRunId, confirm);
                if (pending != null) {
                    log.info(
                            "[SubagentLifecycle] 子 Agent 等待确认 parentRun={} child={} session={} confirmation={}",
                            parentRunId, childAgent, childSession, pending.confirmationId());
                    tracker.markWaiting(
                            parentRunId,
                            childSession,
                            childAgent,
                            pending.confirmationId(),
                            pending.expiresAtMs());
                } else {
                    tracker.markWaiting(parentRunId, childSession, childAgent, null, 0L);
                }
            } else if (event instanceof RequestStopEvent stop
                    && stop.getGenerateReason() == GenerateReason.PERMISSION_ASKING) {
                waitingConfirmation.set(true);
            } else if (event instanceof AgentResultEvent resultEvent
                    && resultEvent.getResult() != null) {
                reason.set(resultEvent.getResult().getGenerateReason());
                String text = resultEvent.getResult().getTextContent();
                if (text != null) {
                    result.setLength(0);
                    result.append(text);
                }
            }
        }).doOnError(failure::set).doFinally(signal -> {
            boolean asking = waitingConfirmation.get()
                    || reason.get() == GenerateReason.PERMISSION_ASKING;
            if (asking && failure.get() == null && signal != SignalType.ON_ERROR) {
                return;
            }
            if (failure.get() != null) {
                tracker.finish(parentRunId, childSession, childAgent,
                        ChildStatus.FAILED, result.toString(),
                        failure.get().getClass().getSimpleName() + ": "
                                + failure.get().getMessage());
            } else if (signal == SignalType.CANCEL) {
                tracker.finish(parentRunId, childSession, childAgent,
                        ChildStatus.CANCELLED, result.toString(), "子 Agent 已被取消");
            } else {
                tracker.finish(parentRunId, childSession, childAgent,
                        ChildStatus.SUCCESS, result.toString(), null);
            }
        });
    }

    private PendingConfirmation getOrCreateChildConfirmation(
            RuntimeContext ctx,
            String childAgent,
            String childSession,
            String parentRunId,
            RequireUserConfirmEvent confirm) {
        if (confirmationStore == null || confirm == null || confirm.getReplyId() == null) {
            return null;
        }
        PendingConfirmation existing =
                confirmationStore.findPendingByReplyId(confirm.getReplyId());
        if (existing != null) {
            return existing;
        }
        String parentAgent = tracker.rootAgent(ctx);
        String parentSession = tracker.rootSession(ctx);
        String userId = ctx.getUserId();
        if (parentAgent == null || parentSession == null || userId == null) {
            return null;
        }
        ApprovalMode mode = approvalPolicyResolver == null
                ? ApprovalMode.SELF
                : approvalPolicyResolver.resolve(childAgent, confirm.getToolCalls());
        String turnId = tracker.rootTurn(ctx);
        return confirmationStore.create(
                parentAgent,
                parentSession,
                userId,
                mode,
                turnId == null || turnId.isBlank() ? "turn-" + parentRunId : turnId,
                parentRunId,
                confirm.getReplyId(),
                confirm.getToolCalls(),
                childAgent,
                childSession);
    }

    private static boolean forwarded(AgentEvent event) {
        return event.getSource() != null && !event.getSource().isBlank();
    }

    private static boolean isApprovalResume(AgentInput input) {
        if (input == null || input.msgs() == null) {
            return false;
        }
        for (Msg message : input.msgs()) {
            Map<String, Object> metadata = message == null ? null : message.getMetadata();
            if (metadata != null
                    && (metadata.containsKey(Msg.METADATA_CONFIRM_RESULTS)
                    || metadata.containsKey(Msg.METADATA_CONFIRM_REQUEST_REPLY_ID))) {
                return true;
            }
        }
        return false;
    }
}

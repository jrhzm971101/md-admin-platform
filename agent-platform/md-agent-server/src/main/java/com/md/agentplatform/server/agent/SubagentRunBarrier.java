package com.md.agentplatform.server.agent;

import com.md.agentplatform.server.agent.SubagentRunTracker.ChildOutcome;
import com.md.agentplatform.server.chat.PendingConfirmationStore;
import com.md.agentplatform.server.runtime.AgentRunExecutionStore;
import io.agentscope.core.agent.RuntimeContext;
import io.agentscope.core.event.AgentEvent;
import io.agentscope.core.event.AgentResultEvent;
import io.agentscope.core.message.GenerateReason;
import io.agentscope.core.message.Msg;
import io.agentscope.core.message.MsgRole;
import io.agentscope.harness.agent.HarnessAgent;
import io.agentscope.harness.agent.subagent.task.BackgroundTask;
import io.agentscope.harness.agent.subagent.task.TaskRepository;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;
import reactor.core.publisher.Flux;

import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CancellationException;
import java.util.concurrent.atomic.AtomicReference;

/**
 * Harness 父 run 的子任务收口栅栏。
 *
 * <p>父 Agent 自己的 ReAct 循环可以正常结束并尝试发出 final，但只要还有平台托管的子任务未终态，
 * 本屏障就暂存这个 final，不让 SSE、归档和执行状态看见“已完成”。子任务全部终态后，平台把
 * 它们的最终结果作为一条合成输入送回父 Agent 再跑一轮，由父 Agent 生成真正包含子结果的结论。
 */
@Component
public class SubagentRunBarrier {

    private static final Logger log = LoggerFactory.getLogger(SubagentRunBarrier.class);

    private final SubagentRunTracker tracker;
    private final PendingConfirmationStore confirmationStore;
    private final AgentRunExecutionStore executionStore;

    SubagentRunBarrier(
            SubagentRunTracker tracker,
            PendingConfirmationStore confirmationStore) {
        this(tracker, confirmationStore, null);
    }

    @Autowired
    public SubagentRunBarrier(
            SubagentRunTracker tracker,
            PendingConfirmationStore confirmationStore,
            AgentRunExecutionStore executionStore) {
        this.tracker = tracker;
        this.confirmationStore = confirmationStore;
        this.executionStore = executionStore;
    }

    public Flux<AgentEvent> guard(
            String parentRunId,
            RuntimeContext ctx,
            HarnessAgent harness,
            Flux<AgentEvent> source) {
        if (tracker == null || parentRunId == null || parentRunId.isBlank()) {
            return source;
        }
        AtomicReference<Set<String>> waitingChildren = new AtomicReference<>();
        Flux<AgentEvent> visible = source.handle((event, sink) -> {
            if (isParentFinal(event)) {
                Set<String> pending = tracker.pendingForParent(parentRunId);
                if (!pending.isEmpty()) {
                    waitingChildren.set(pending);
                    log.info("[SubagentBarrier] 父 Agent 准备收口但子任务未完成 parentRun={} children={}",
                            parentRunId, pending);
                    return;
                }
            }
            sink.next(event);
        });

        Flux<AgentEvent> gated = visible.concatWith(Flux.defer(() -> {
            Set<String> pending = waitingChildren.get();
            if (pending == null || pending.isEmpty()) {
                return Flux.empty();
            }
            return tracker.awaitOutcomes(parentRunId, pending).flatMapMany(outcomes -> {
                if (tracker.isCancelled(parentRunId)) {
                    return Flux.error(new CancellationException("父 Agent 已取消"));
                }
                log.info("[SubagentBarrier] 子任务全部终态，继续父 Agent parentRun={} outcomes={}",
                        parentRunId, outcomes.size());
                tracker.acknowledge(parentRunId, pending);
                ctx.put(SubagentRunTracker.CONTINUATION_ATTR, Boolean.TRUE);
                return guard(
                        parentRunId,
                        ctx,
                        harness,
                        harness.streamEvents(List.of(continuationMessage(parentRunId, outcomes)), ctx));
            });
        }));

        return gated
                .doOnCancel(() -> cancelTree(parentRunId, ctx, harness))
                .doOnError(error -> cancelTree(parentRunId, ctx, harness))
                .doFinally(signal -> tracker.release(parentRunId));
    }

    /** 显式停止、超时或租约丢失时调用；父子调用树一起终止。 */
    public void cancelChildren(String parentRunId, RuntimeContext ctx, HarnessAgent harness) {
        cancelTree(parentRunId, ctx, harness);
    }

    private void cancelTree(
            String parentRunId,
            RuntimeContext ctx,
            HarnessAgent harness) {
        if (parentRunId == null) {
            return;
        }
        List<ChildOutcome> cancelled = tracker.cancelActive(parentRunId, "父 Agent 已停止");
        if (confirmationStore != null) {
            try {
                confirmationStore.cancelPendingForParentRun(parentRunId);
            } catch (RuntimeException error) {
                log.warn("[SubagentBarrier] 关闭子确认单失败 parentRun={} err={}",
                        parentRunId, error.toString());
            }
        }
        for (ChildOutcome child : cancelled) {
            if (executionStore != null && child.executionRunId() != null
                    && !child.executionRunId().isBlank()) {
                try {
                    executionStore.requestCancel(
                            child.executionRunId(),
                            "parent-agent",
                            "父 Agent 已停止",
                            System.currentTimeMillis());
                } catch (RuntimeException error) {
                    log.warn("[SubagentBarrier] 取消失去子执行失败 run={} err={}",
                            child.executionRunId(), error.toString());
                }
            }
        }
        if (harness == null || harness.getTaskRepository() == null || ctx == null) {
            return;
        }
        TaskRepository repository = harness.getTaskRepository();
        try {
            for (BackgroundTask task : repository.listTasks(ctx, ctx.getSessionId(), null)) {
                if (!task.isCompleted() && task.getTaskId() != null) {
                    repository.cancelTask(ctx, ctx.getSessionId(), task.getTaskId());
                }
            }
        } catch (RuntimeException error) {
            log.warn("[SubagentBarrier] 取消框架后台任务失败 parentRun={} err={}",
                    parentRunId, error.toString());
        }
    }

    private static boolean isParentFinal(AgentEvent event) {
        if (!(event instanceof AgentResultEvent result)
                || (result.getSource() != null && !result.getSource().isBlank())
                || result.getResult() == null) {
            return false;
        }
        return result.getResult().getGenerateReason() != GenerateReason.PERMISSION_ASKING;
    }

    private static Msg continuationMessage(String parentRunId, List<ChildOutcome> outcomes) {
        StringBuilder text = new StringBuilder();
        text.append("<system-reminder>\n")
                .append("平台托管的子 Agent 已全部结束。请基于下面的最终结果继续完成原任务，")
                .append("向用户给出完整结论；不要重复派发已经完成的任务。\n\n");
        int index = 1;
        for (ChildOutcome outcome : outcomes) {
            text.append(index++).append(". ")
                    .append(outcome.agentName() == null ? "子 Agent" : outcome.agentName())
                    .append("（session=").append(outcome.sessionId()).append("，状态=")
                    .append(outcome.status()).append("）\n");
            if (outcome.result() != null && !outcome.result().isBlank()) {
                text.append(outcome.result()).append("\n");
            } else if (outcome.error() != null && !outcome.error().isBlank()) {
                text.append("失败原因：").append(outcome.error()).append("\n");
            }
            text.append('\n');
        }
        text.append("parentRunId=").append(parentRunId).append("\n</system-reminder>");
        return Msg.builder()
                .role(MsgRole.USER)
                .textContent(text.toString())
                .metadata(Map.of(Msg.METADATA_SYNTHETIC, true))
                .build();
    }
}

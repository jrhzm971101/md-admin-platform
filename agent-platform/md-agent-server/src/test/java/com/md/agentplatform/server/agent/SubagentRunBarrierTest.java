package com.md.agentplatform.server.agent;

import com.md.agentplatform.server.agent.SubagentRunTracker.ChildStatus;
import com.md.agentplatform.server.chat.PendingConfirmationStore;
import com.md.agentplatform.server.trace.AgentTraceRegistry;
import io.agentscope.core.agent.RuntimeContext;
import io.agentscope.core.event.AgentEvent;
import io.agentscope.core.event.AgentResultEvent;
import io.agentscope.core.message.GenerateReason;
import io.agentscope.core.message.Msg;
import io.agentscope.core.message.MsgRole;
import io.agentscope.harness.agent.HarnessAgent;
import org.junit.jupiter.api.Test;
import reactor.core.publisher.Flux;

import java.time.Duration;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CancellationException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.mock;

class SubagentRunBarrierTest {

    @Test
    void suppressesParentFinalUntilChildrenFinishThenContinuesWithTheirResults() {
        SubagentRunTracker tracker = new SubagentRunTracker();
        SubagentRunBarrier barrier =
                new SubagentRunBarrier(tracker, PendingConfirmationStore.inMemory());
        RuntimeContext ctx = RuntimeContext.builder()
                .userId("admin")
                .sessionId("console-parent")
                .put(AgentTraceRegistry.RUN_ID_ATTR, "run-parent")
                .build();
        tracker.bindRootContext(ctx, "parent_agent", "console-parent", "turn-parent");
        tracker.markRunning("run-parent", "sub-child", "child_agent", "run-child");

        Msg preliminary = Msg.builder()
                .role(MsgRole.ASSISTANT)
                .textContent("尚未拿到子任务结果")
                .generateReason(GenerateReason.MODEL_STOP)
                .build();
        Msg finalized = Msg.builder()
                .role(MsgRole.ASSISTANT)
                .textContent("结合子任务结果后的最终回答")
                .generateReason(GenerateReason.MODEL_STOP)
                .build();
        HarnessAgent harness = mock(HarnessAgent.class);
        AtomicReference<List<Msg>> continuationInput = new AtomicReference<>();
        doAnswer(invocation -> {
            continuationInput.set(invocation.getArgument(0));
            return Flux.<AgentEvent>just(new AgentResultEvent(finalized));
        }).when(harness).streamEvents(anyList(), eq(ctx));

        CompletableFuture<Void> finishChild = CompletableFuture.runAsync(() -> {
            try {
                TimeUnit.MILLISECONDS.sleep(150L);
            } catch (InterruptedException error) {
                Thread.currentThread().interrupt();
            }
            tracker.finish(
                    "run-parent",
                    "sub-child",
                    "child_agent",
                    ChildStatus.SUCCESS,
                    "SQL 结果：数据库列表已核对完成",
                    null);
        });

        List<AgentEvent> events = barrier.guard(
                        "run-parent",
                        ctx,
                        harness,
                        Flux.just(new AgentResultEvent(preliminary)))
                .collectList()
                .block(Duration.ofSeconds(3));
        finishChild.join();

        assertEquals(1, events.size());
        AgentResultEvent result = (AgentResultEvent) events.get(0);
        assertEquals("结合子任务结果后的最终回答", result.getResult().getTextContent());
        assertFalse(result.getResult().getTextContent().contains("尚未拿到"));
        assertTrue(continuationInput.get().get(0).getTextContent()
                .contains("SQL 结果：数据库列表已核对完成"));
        assertTrue(Boolean.TRUE.equals(
                continuationInput.get().get(0).getMetadata().get(Msg.METADATA_SYNTHETIC)));
    }

    @Test
    void parentWithoutActiveChildrenPassesFinalThroughImmediately() {
        SubagentRunTracker tracker = new SubagentRunTracker();
        SubagentRunBarrier barrier =
                new SubagentRunBarrier(tracker, PendingConfirmationStore.inMemory());
        RuntimeContext ctx = RuntimeContext.builder()
                .userId("admin")
                .sessionId("console-parent")
                .put(AgentTraceRegistry.RUN_ID_ATTR, "run-parent")
                .build();
        tracker.bindRootContext(ctx, "parent_agent", "console-parent", "turn-parent");
        Msg finalMsg = Msg.builder()
                .role(MsgRole.ASSISTANT)
                .textContent("直接完成")
                .generateReason(GenerateReason.MODEL_STOP)
                .build();

        List<AgentEvent> events = barrier.guard(
                        "run-parent",
                        ctx,
                        mock(HarnessAgent.class),
                        Flux.just(new AgentResultEvent(finalMsg)))
                .collectList()
                .block(Duration.ofSeconds(1));

        assertEquals(1, events.size());
        assertEquals("直接完成",
                ((AgentResultEvent) events.get(0)).getResult().getTextContent());
        assertFalse(tracker.hasActiveChildren("run-parent"));
    }

    @Test
    void childFinishedJustBeforeParentFinalStillForcesParentToConsumeItsResult() {
        SubagentRunTracker tracker = new SubagentRunTracker();
        SubagentRunBarrier barrier =
                new SubagentRunBarrier(tracker, PendingConfirmationStore.inMemory());
        RuntimeContext ctx = RuntimeContext.builder()
                .userId("admin")
                .sessionId("console-parent")
                .put(AgentTraceRegistry.RUN_ID_ATTR, "run-parent")
                .build();
        tracker.bindRootContext(ctx, "parent_agent", "console-parent", "turn-parent");
        tracker.markRunning("run-parent", "sub-child", "child_agent", "run-child");
        tracker.finish(
                "run-parent", "sub-child", "child_agent",
                ChildStatus.SUCCESS, "竞态窗口内完成的子结果", null);

        Msg preliminary = Msg.builder()
                .role(MsgRole.ASSISTANT)
                .textContent("尚未包含子结果")
                .generateReason(GenerateReason.MODEL_STOP)
                .build();
        Msg completed = Msg.builder()
                .role(MsgRole.ASSISTANT)
                .textContent("已包含子结果")
                .generateReason(GenerateReason.MODEL_STOP)
                .build();
        HarnessAgent harness = mock(HarnessAgent.class);
        doAnswer(invocation -> Flux.<AgentEvent>just(new AgentResultEvent(completed)))
                .when(harness).streamEvents(anyList(), eq(ctx));

        List<AgentEvent> events = barrier.guard(
                        "run-parent",
                        ctx,
                        harness,
                        Flux.just(new AgentResultEvent(preliminary)))
                .collectList()
                .block(Duration.ofSeconds(1));

        assertEquals(1, events.size());
        assertEquals("已包含子结果",
                ((AgentResultEvent) events.get(0)).getResult().getTextContent());
    }

    @Test
    void cancellingParentNeverStartsContinuationAfterWaitingChildrenEnd() {
        SubagentRunTracker tracker = new SubagentRunTracker();
        SubagentRunBarrier barrier =
                new SubagentRunBarrier(tracker, PendingConfirmationStore.inMemory());
        RuntimeContext ctx = RuntimeContext.builder()
                .userId("admin")
                .sessionId("console-parent")
                .put(AgentTraceRegistry.RUN_ID_ATTR, "run-parent")
                .build();
        tracker.bindRootContext(ctx, "parent_agent", "console-parent", "turn-parent");
        tracker.markWaiting(
                "run-parent", "sub-child", "child_agent", "cfm-1",
                System.currentTimeMillis() + 60_000L);
        Msg preliminary = Msg.builder()
                .role(MsgRole.ASSISTANT)
                .textContent("等待子任务")
                .generateReason(GenerateReason.MODEL_STOP)
                .build();
        HarnessAgent harness = mock(HarnessAgent.class);

        Flux<AgentEvent> guarded = barrier.guard(
                "run-parent", ctx, harness,
                Flux.just(new AgentResultEvent(preliminary)));
        CompletableFuture.runAsync(() -> {
            try {
                TimeUnit.MILLISECONDS.sleep(120L);
            } catch (InterruptedException error) {
                Thread.currentThread().interrupt();
            }
            barrier.cancelChildren("run-parent", ctx, harness);
        });

        assertThrows(CancellationException.class,
                () -> guarded.collectList().block(Duration.ofSeconds(2)));
    }
}

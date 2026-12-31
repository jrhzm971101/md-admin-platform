package com.md.agentplatform.server.agent;

import com.md.agentplatform.server.agent.SubagentRunTracker.ChildStatus;
import com.md.agentplatform.server.chat.PendingConfirmationStore;
import com.md.agentplatform.server.trace.AgentTraceRegistry;
import io.agentscope.core.agent.RuntimeContext;
import io.agentscope.core.event.AgentEvent;
import io.agentscope.core.event.AgentResultEvent;
import io.agentscope.core.message.Msg;
import io.agentscope.core.message.MsgRole;
import io.agentscope.core.message.TextBlock;
import io.agentscope.core.model.ChatResponse;
import io.agentscope.core.model.GenerateOptions;
import io.agentscope.core.model.Model;
import io.agentscope.core.model.ToolSchema;
import io.agentscope.harness.agent.HarnessAgent;
import org.junit.jupiter.api.Test;
import reactor.core.publisher.Flux;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** 用真实 HarnessAgent + 桩模型验证：屏障不是只延迟事件，而是真的再跑一轮父模型。 */
class SubagentBarrierHarnessIntegrationTest {

    @Test
    void finishedChildrenAreFedBackIntoARealHarnessInvocationBeforeParentCompletes()
            throws Exception {
        Path temp = Files.createTempDirectory("subagent-barrier-harness");
        try {
            AtomicInteger modelCalls = new AtomicInteger();
            List<List<Msg>> capturedCalls = new ArrayList<>();
            Model model = new Model() {
                @Override
                public Flux<ChatResponse> stream(
                        List<Msg> messages, List<ToolSchema> tools, GenerateOptions options) {
                    int call = modelCalls.incrementAndGet();
                    capturedCalls.add(List.copyOf(messages));
                    return Flux.just(ChatResponse.builder()
                            .content(List.of(TextBlock.builder()
                                    .text(call == 1 ? "初步回答" : "融合子结果后的最终回答")
                                    .build()))
                            .build());
                }

                @Override
                public String getModelName() {
                    return "stub-model";
                }
            };
            HarnessAgent harness = HarnessAgent.builder()
                    .name("parent_agent")
                    .workspace(temp)
                    .model(model)
                    .build();
            SubagentRunTracker tracker = new SubagentRunTracker();
            SubagentRunBarrier barrier =
                    new SubagentRunBarrier(tracker, PendingConfirmationStore.inMemory());
            RuntimeContext ctx = RuntimeContext.builder()
                    .userId("admin")
                    .sessionId("console-parent")
                    .put(AgentTraceRegistry.RUN_ID_ATTR, "run-parent")
                    .build();
            tracker.bindRootContext(ctx, "parent_agent", "console-parent", "turn-parent");
            tracker.markRunning("run-parent", "sub-child", "child_agent", null);

            CompletableFuture<List<AgentEvent>> result = barrier.guard(
                            "run-parent",
                            ctx,
                            harness,
                            harness.streamEvents(List.of(userMessage("开始任务")), ctx))
                    .collectList()
                    .toFuture();

            long deadline = System.currentTimeMillis() + 3_000L;
            while (modelCalls.get() == 0 && System.currentTimeMillis() < deadline) {
                TimeUnit.MILLISECONDS.sleep(20L);
            }
            assertEquals(1, modelCalls.get());
            assertFalse(result.isDone(), "子任务未结束时，父 Harness 的查询流不能收口");

            tracker.finish(
                    "run-parent",
                    "sub-child",
                    "child_agent",
                    ChildStatus.SUCCESS,
                    "子任务返回值：schema=uat",
                    null);

            List<AgentEvent> events = result.get(5, TimeUnit.SECONDS);
            assertEquals(2, modelCalls.get(), "子任务完成后必须再调用父模型进行汇总");
            AgentResultEvent finalResult = events.stream()
                    .filter(AgentResultEvent.class::isInstance)
                    .map(AgentResultEvent.class::cast)
                    .filter(event -> event.getSource() == null)
                    .reduce((first, second) -> second)
                    .orElseThrow();
            assertEquals("融合子结果后的最终回答",
                    finalResult.getResult().getTextContent());
            assertTrue(capturedCalls.get(1).stream()
                    .anyMatch(message -> message.getTextContent() != null
                            && message.getTextContent().contains("子任务返回值：schema=uat")),
                    "第二轮父模型调用必须看到子任务最终结果");
        } finally {
            try (var paths = Files.walk(temp)) {
                paths.sorted(Comparator.reverseOrder()).forEach(path -> {
                    try {
                        Files.deleteIfExists(path);
                    } catch (Exception ignored) {
                    }
                });
            }
        }
    }

    private static Msg userMessage(String text) {
        return Msg.builder().role(MsgRole.USER).textContent(text).build();
    }
}

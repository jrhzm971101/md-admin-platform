package com.md.agentplatform.server.agent.middleware;

import com.md.agentplatform.server.config.ContextProperties;
import io.agentscope.core.ReActAgent;
import io.agentscope.core.agent.RuntimeContext;
import io.agentscope.core.event.AgentEvent;
import io.agentscope.core.message.Msg;
import io.agentscope.core.message.MsgRole;
import io.agentscope.core.message.TextBlock;
import io.agentscope.core.message.ToolResultBlock;
import io.agentscope.core.message.ToolUseBlock;
import io.agentscope.core.middleware.ReasoningInput;
import io.agentscope.core.model.Model;
import io.agentscope.core.state.AgentState;
import io.agentscope.harness.agent.memory.compaction.TokenCounterUtil;
import org.junit.jupiter.api.Test;
import reactor.core.publisher.Flux;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class ReactContextGuardMiddlewareTest {

    @Test
    void trimsOldToolResultsBeforeDroppingConversation() {
        ReactContextGuardMiddleware middleware = middleware(2_000, 0);
        List<Msg> messages = List.of(
                user("old user"),
                assistantToolCall("call-old"),
                toolResult("call-old", "A".repeat(12_000)),
                user("latest question"));

        ReactContextGuardMiddleware.TrimResult result = middleware.guardMessages(messages);

        assertTrue(result.toolResultsPruned() > 0);
        String toolText = result.messages().stream()
                .flatMap(msg -> msg.getContent().stream())
                .filter(ToolResultBlock.class::isInstance)
                .map(ToolResultBlock.class::cast)
                .findFirst()
                .orElseThrow()
                .getOutput().stream()
                .filter(TextBlock.class::isInstance)
                .map(TextBlock.class::cast)
                .map(TextBlock::getText)
                .findFirst()
                .orElseThrow();
        assertTrue(toolText.contains("content trimmed"));
        assertTrue(result.tokensAfter() <= 2_000);
    }

    @Test
    void keepsRecentMessagesOnUserBoundaryAndNeverStartsWithTool() {
        ReactContextGuardMiddleware middleware = middleware(400, 0);
        List<Msg> messages = List.of(
                user("turn 1 ".repeat(80)),
                assistant("answer 1 ".repeat(80)),
                user("turn 2"),
                assistantToolCall("call-2"),
                toolResult("call-2", "tool output ".repeat(200)),
                user("latest question"));

        ReactContextGuardMiddleware.TrimResult result = middleware.guardMessages(messages);

        assertTrue(result.messagesDropped() > 0);
        List<Msg> conversation = result.messages().stream()
                .filter(msg -> msg.getRole() != MsgRole.SYSTEM)
                .toList();
        assertFalse(conversation.isEmpty());
        assertFalse(conversation.get(0).getRole() == MsgRole.TOOL,
                "保留窗口不能从工具结果开始");
        assertTrue(conversation.stream().anyMatch(msg -> msg.getRole() == MsgRole.USER
                && "latest question".equals(msg.getTextContent())));
        assertTrue(result.tokensAfter() <= 400);
    }

    @Test
    void updatesCanonicalStateAndCurrentReasoningInputTogether() {
        Model model = mock(Model.class);
        ReactContextGuardMiddleware middleware = middleware(500, 0);
        ReActAgent agent = mock(ReActAgent.class);
        when(agent.getName()).thenReturn("react-agent");
        AgentState state = AgentState.builder().build();
        List<Msg> conversation = List.of(
                user("old ".repeat(1000)),
                assistant("old answer ".repeat(1000)),
                user("latest"));
        state.contextMutable().addAll(conversation);
        RuntimeContext ctx = RuntimeContext.builder().agentState(state).build();
        ReasoningInput input = new ReasoningInput(conversation, List.of(), null);
        AtomicReference<List<Msg>> forwarded = new AtomicReference<>();

        middleware.onReasoning(agent, ctx, input, trimmed -> {
            forwarded.set(trimmed.messages());
            return Flux.empty();
        }).collectList().block();

        assertEquals(forwarded.get().size(), state.contextMutable().size(),
                "本次模型输入和持久化 state 必须同步裁剪");
        assertTrue(TokenCounterUtil.calculateToken(forwarded.get()) <= 500);
    }

    @Test
    void contextOverflowRetriesOnlyOnceWithEmergencyTrim() {
        // 首轮不触发常规预算裁剪，专门验证模型返回 overflow 后的紧急重试路径。
        ReactContextGuardMiddleware middleware = middleware(Integer.MAX_VALUE, 0);
        ReActAgent agent = mock(ReActAgent.class);
        when(agent.getName()).thenReturn("react-agent");
        AgentState state = AgentState.builder().build();
        List<Msg> messages = List.of(
                user("first ".repeat(2000)),
                assistant("second ".repeat(2000)),
                user("latest"));
        state.contextMutable().addAll(messages);
        RuntimeContext ctx = RuntimeContext.builder().agentState(state).build();
        AtomicInteger calls = new AtomicInteger();
        List<Integer> textLengths = new ArrayList<>();

        middleware.onReasoning(agent, ctx,
                new ReasoningInput(messages, List.of(), null),
                input -> {
                    textLengths.add(totalTextLength(input.messages()));
                    if (calls.incrementAndGet() == 1) {
                        return Flux.error(new RuntimeException("context_length_exceeded"));
                    }
                    return Flux.empty();
                }).collectList().block();

        assertEquals(2, calls.get(), "overflow 只能重试一次");
        assertTrue(textLengths.get(1) < textLengths.get(0), "text lengths=" + textLengths);
    }

    @Test
    void twoHundredTurnsStayWithinHardContextBudget() {
        ReactContextGuardMiddleware middleware = middleware(2_000, 2);
        List<Msg> messages = new ArrayList<>();
        for (int i = 0; i < 200; i++) {
            messages.add(user("question " + i + " " + "q".repeat(300)));
            messages.add(assistant("answer " + i + " " + "a".repeat(300)));
        }
        messages.add(user("latest question"));

        ReactContextGuardMiddleware.TrimResult result = middleware.guardMessages(messages);

        assertTrue(result.tokensAfter() <= 2_000);
        assertTrue(result.messagesDropped() > 0);
        assertTrue(result.messages().stream()
                .anyMatch(msg -> "latest question".equals(msg.getTextContent())));
    }

    @Test
    void usesConfiguredWindowRatioAndFallbackBudget() {
        Model windowed = mock(Model.class);
        when(windowed.getContextWindowSize()).thenReturn(1_000);
        ContextProperties.React configured = defaults();
        configured.setWindowRatioPercent(25);
        configured.setFallbackBudgetTokens(300);

        ReactContextGuardMiddleware fromWindow =
                new ReactContextGuardMiddleware(windowed, null, configured);
        var windowResult = fromWindow.guardMessages(List.of(user("x".repeat(1_000))));
        assertTrue(windowResult.tokensAfter() <= 250,
                "窗口 1000、比例 25% 时预算应为 250，实际=" + windowResult.tokensAfter());

        Model noWindow = mock(Model.class);
        when(noWindow.getContextWindowSize()).thenReturn(0);
        ReactContextGuardMiddleware fromFallback =
                new ReactContextGuardMiddleware(noWindow, null, configured);
        var fallbackResult = fromFallback.guardMessages(List.of(user("x".repeat(1_000))));
        assertTrue(fallbackResult.tokensAfter() <= 300,
                "无模型窗口时应使用配置的回退预算 300，实际=" + fallbackResult.tokensAfter());
    }

    private static ReactContextGuardMiddleware middleware(int budget, int recentToolResults) {
        Model model = mock(Model.class);
        when(model.getContextWindowSize()).thenReturn(0);
        ContextProperties.React defaults = defaults();
        defaults.setKeepMessages(4);
        defaults.setRecentToolResults(recentToolResults);
        defaults.setOverflowKeepMessages(2);
        defaults.setOverflowToolPreviewChars(20);
        return new ReactContextGuardMiddleware(model, budget, defaults);
    }

    private static ContextProperties.React defaults() {
        ContextProperties.React defaults = new ContextProperties.React();
        defaults.setToolResultMaxChars(200);
        defaults.setToolResultPreviewChars(50);
        return defaults;
    }

    private static Msg user(String text) {
        return Msg.builderForRole(MsgRole.USER).textContent(text).build();
    }

    private static Msg assistant(String text) {
        return Msg.builderForRole(MsgRole.ASSISTANT).textContent(text).build();
    }

    private static Msg assistantToolCall(String callId) {
        return Msg.builderForRole(MsgRole.ASSISTANT)
                .content(new ToolUseBlock(callId, "read_table", Map.of("page", 1)))
                .build();
    }

    private static Msg toolResult(String callId, String text) {
        return Msg.builderForRole(MsgRole.TOOL)
                .content(new ToolResultBlock(callId, "read_table",
                        List.of(TextBlock.builder().text(text).build())))
                .build();
    }

    private static int totalTextLength(List<Msg> messages) {
        return messages.stream()
                .filter(msg -> msg.getTextContent() != null)
                .mapToInt(msg -> msg.getTextContent().length())
                .sum();
    }
}

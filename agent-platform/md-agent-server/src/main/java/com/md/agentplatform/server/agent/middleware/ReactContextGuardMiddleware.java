package com.md.agentplatform.server.agent.middleware;

import com.md.agentplatform.server.config.ContextProperties;
import io.agentscope.core.ReActAgent;
import io.agentscope.core.agent.Agent;
import io.agentscope.core.agent.RuntimeContext;
import io.agentscope.core.event.AgentEvent;
import io.agentscope.core.message.ContentBlock;
import io.agentscope.core.message.Msg;
import io.agentscope.core.message.MsgRole;
import io.agentscope.core.message.TextBlock;
import io.agentscope.core.message.ToolResultBlock;
import io.agentscope.core.middleware.MiddlewareBase;
import io.agentscope.core.middleware.ReasoningInput;
import io.agentscope.core.model.Model;
import io.agentscope.core.state.AgentState;
import io.agentscope.harness.agent.memory.compaction.TokenCounterUtil;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import reactor.core.publisher.Flux;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Function;

/**
 * 普通 REACT 的轻量上下文守卫。
 *
 * <p>它不生成摘要、不写长期记忆、不访问 workspace，只保证传给模型的上下文有硬上界：
 * <ol>
 *   <li>裁剪过早的大工具结果，只保留首尾预览；</li>
 *   <li>保留最近消息，并在 USER 边界删除最旧完整轮次；</li>
 *   <li>必要时截断单条超长文本；</li>
 *   <li>模型仍报告 context overflow 时，紧急裁剪并重试一次。</li>
 * </ol>
 *
 * <p>这是“有界上下文”策略，不是“完整记忆”策略。被删除的旧上下文不会自动恢复。
 */
public class ReactContextGuardMiddleware implements MiddlewareBase {

    private static final Logger log = LoggerFactory.getLogger(ReactContextGuardMiddleware.class);

    private final Model model;
    private final Integer configuredBudgetTokens;
    private final int contextWindowRatioPercent;
    private final int fallbackBudgetTokens;
    private final int toolResultMaxChars;
    private final int toolResultPreviewChars;
    private final int keepMessages;
    private final int recentToolResults;
    private final int overflowKeepMessages;
    private final int overflowToolPreviewChars;

    public ReactContextGuardMiddleware(
            Model model,
            Integer configuredBudgetTokens,
            ContextProperties.React defaults) {
        this(model, configuredBudgetTokens,
                defaults.getWindowRatioPercent(),
                defaults.getFallbackBudgetTokens(),
                defaults.getToolResultMaxChars(),
                defaults.getToolResultPreviewChars(),
                defaults.getKeepMessages(),
                defaults.getRecentToolResults(),
                defaults.getOverflowKeepMessages(),
                defaults.getOverflowToolPreviewChars());
    }

    ReactContextGuardMiddleware(
            Model model,
            Integer configuredBudgetTokens,
            int contextWindowRatioPercent,
            int fallbackBudgetTokens,
            int toolResultMaxChars,
            int toolResultPreviewChars,
            int keepMessages,
            int recentToolResults,
            int overflowKeepMessages,
            int overflowToolPreviewChars) {
        this.model = model;
        this.configuredBudgetTokens = configuredBudgetTokens;
        this.contextWindowRatioPercent = Math.max(1, Math.min(100, contextWindowRatioPercent));
        this.fallbackBudgetTokens = Math.max(1, fallbackBudgetTokens);
        this.toolResultMaxChars = Math.max(100, toolResultMaxChars);
        this.toolResultPreviewChars = Math.max(50, toolResultPreviewChars);
        this.keepMessages = Math.max(2, keepMessages);
        this.recentToolResults = Math.max(0, recentToolResults);
        this.overflowKeepMessages = Math.max(1, overflowKeepMessages);
        this.overflowToolPreviewChars = Math.max(50, overflowToolPreviewChars);
    }

    /**
     * 放在用户 middleware 之后、REACT 核心推理之前。
     */
    @Override
    public int order() {
        return 0;
    }

    @Override
    public Flux<AgentEvent> onReasoning(
            Agent agent,
            RuntimeContext ctx,
            ReasoningInput input,
            Function<ReasoningInput, Flux<AgentEvent>> next) {
        RuntimeContext rc = ctx == null ? RuntimeContext.empty() : ctx;
        List<Msg> original = input == null || input.messages() == null ? List.of() : input.messages();
        TrimResult guarded;
        try {
            guarded = guardMessages(original);
        } catch (ReactContextOverflowException e) {
            ContextTelemetry.publish(rc, agent.getName(), Map.of(
                    "contextSource", "react_guard",
                    "contextBudgetTokens", effectiveBudgetTokens(),
                    "contextTokensBefore", TokenCounterUtil.calculateToken(original),
                    "contextGuardError", e.getMessage()));
            return Flux.error(e);
        }

        Map<String, Object> telemetry = new java.util.LinkedHashMap<>();
        telemetry.put("contextSource", "react_guard");
        telemetry.put("contextBudgetTokens", effectiveBudgetTokens());
        telemetry.put("contextTokensBefore", guarded.tokensBefore());
        telemetry.put("contextTokensAfter", guarded.tokensAfter());
        telemetry.put("contextToolResultsPruned", guarded.toolResultsPruned());
        telemetry.put("contextMessagesDropped", guarded.messagesDropped());
        telemetry.put("contextTruncated", guarded.truncated());
        telemetry.put("contextOverflowRetried", false);
        ContextTelemetry.publish(rc, agent.getName(), telemetry);

        if (guarded.changed() && agent instanceof ReActAgent react) {
            log.info("[ReactContextGuard] trimmed agent={} session={} before={} after={} "
                            + "toolResultsPruned={} messagesDropped={} truncated={}",
                    agent.getName(), rc.getSessionId(),
                    guarded.tokensBefore(), guarded.tokensAfter(),
                    guarded.toolResultsPruned(), guarded.messagesDropped(), guarded.truncated());
            applyState(react, rc, guarded.messages());
        }
        ReasoningInput guardedInput = input == null
                ? new ReasoningInput(guarded.messages(), List.of(), null)
                : new ReasoningInput(guarded.messages(), input.tools(), input.options());

        return invokeWithOverflowRetry(agent, rc, guardedInput, guarded.messages(), telemetry, next);
    }

    private Flux<AgentEvent> invokeWithOverflowRetry(
            Agent agent,
            RuntimeContext rc,
            ReasoningInput input,
            List<Msg> currentMessages,
            Map<String, Object> telemetry,
            Function<ReasoningInput, Flux<AgentEvent>> next) {
        AtomicBoolean retried = new AtomicBoolean();
        return next.apply(input).onErrorResume(error -> {
            if (retried.get() || !isContextOverflow(error)) {
                return Flux.error(error);
            }
            retried.set(true);
            List<Msg> emergency = emergencyTrim(currentMessages);
            if (agent instanceof ReActAgent react) {
                applyState(react, rc, emergency);
            }
            log.warn("[ReactContextGuard] context overflow recovered agent={} session={} before={} after={}",
                    agent.getName(), rc.getSessionId(),
                    TokenCounterUtil.calculateToken(currentMessages),
                    TokenCounterUtil.calculateToken(emergency));
            telemetry.put("contextTokensAfter", TokenCounterUtil.calculateToken(emergency));
            telemetry.put("contextOverflowRetried", true);
            ContextTelemetry.publish(rc, agent.getName(), telemetry);
            ReasoningInput retryInput =
                    new ReasoningInput(emergency, input.tools(), input.options());
            return next.apply(retryInput);
        });
    }

    /**
     * Package-visible for focused unit tests.
     */
    TrimResult guardMessages(List<Msg> messages) {
        if (messages == null || messages.isEmpty()) {
            return new TrimResult(List.of(), 0, 0, false, 0, 0);
        }
        int budget = effectiveBudgetTokens();
        int before = TokenCounterUtil.calculateToken(messages);
        if (before <= budget) {
            return new TrimResult(List.copyOf(messages), 0, 0, false, before, before);
        }

        SplitMessages split = splitSystem(messages);
        List<Msg> conversation = split.conversation();
        int toolPruned = 0;
        int messagesDropped = 0;
        boolean truncated = false;

        ToolPruneResult pruned = pruneToolResults(conversation, recentToolResults, toolResultPreviewChars);
        conversation = pruned.messages();
        toolPruned += pruned.count();
        if (tokens(split.system(), conversation) <= budget) {
            return result(split.system(), conversation, toolPruned, messagesDropped, truncated, before);
        }

        KeepResult kept = keepRecentMessages(conversation, keepMessages);
        conversation = kept.messages();
        messagesDropped += kept.dropped();
        while (tokens(split.system(), conversation) > budget) {
            List<Msg> shorter = dropOldestTurn(conversation);
            if (shorter == conversation || shorter.size() == conversation.size()) {
                break;
            }
            messagesDropped += conversation.size() - shorter.size();
            conversation = shorter;
        }
        if (tokens(split.system(), conversation) <= budget) {
            return result(split.system(), conversation, toolPruned, messagesDropped, truncated, before);
        }

        TruncateResult textTrim = truncateTextMessages(conversation, budget);
        conversation = textTrim.messages();
        truncated = textTrim.changed();
        if (tokens(split.system(), conversation) > budget) {
            List<Msg> minimal = emergencyTrim(join(split.system(), conversation));
            SplitMessages minimalSplit = splitSystem(minimal);
            conversation = minimalSplit.conversation();
            messagesDropped += Math.max(0, split.conversation().size() - conversation.size());
            truncated = true;
        }
        if (tokens(split.system(), conversation) > budget) {
            throw new ReactContextOverflowException(
                    "REACT 上下文在裁剪后仍超过预算: budget=" + budget
                            + " actual=" + tokens(split.system(), conversation));
        }
        return result(split.system(), conversation, toolPruned, messagesDropped, truncated, before);
    }

    private List<Msg> emergencyTrim(List<Msg> messages) {
        SplitMessages split = splitSystem(messages);
        List<Msg> conversation = split.conversation();
        ToolPruneResult pruned =
                pruneToolResults(conversation, 0, overflowToolPreviewChars);
        conversation = pruned.messages();
        KeepResult kept = keepRecentMessages(conversation, overflowKeepMessages);
        conversation = truncateTextMessages(kept.messages(), effectiveBudgetTokens()).messages();
        return join(split.system(), conversation);
    }

    private ToolPruneResult pruneToolResults(
            List<Msg> messages,
            int protectedToolResults,
            int previewChars) {
        List<Msg> result = new ArrayList<>(messages);
        int protectedCount = 0;
        int prunedCount = 0;
        for (int i = result.size() - 1; i >= 0; i--) {
            Msg message = result.get(i);
            if (message == null || message.getContent() == null) {
                continue;
            }
            boolean changed = false;
            List<ContentBlock> rebuilt = new ArrayList<>(message.getContent());
            for (int j = rebuilt.size() - 1; j >= 0; j--) {
                ContentBlock block = rebuilt.get(j);
                if (!(block instanceof ToolResultBlock toolResult)) {
                    continue;
                }
                if (protectedCount < protectedToolResults) {
                    protectedCount++;
                    continue;
                }
                String text = toolResultText(toolResult);
                if (text.length() <= toolResultMaxChars) {
                    continue;
                }
                rebuilt.set(j, withPreview(toolResult, preview(text, previewChars)));
                changed = true;
                prunedCount++;
            }
            if (changed) {
                result.set(i, rebuildMessage(message, rebuilt));
            }
        }
        return new ToolPruneResult(result, prunedCount);
    }

    private KeepResult keepRecentMessages(List<Msg> messages, int keepCount) {
        if (messages.size() <= keepCount) {
            return new KeepResult(messages, 0);
        }
        int latestUser = lastRoleIndex(messages, MsgRole.USER);
        int start = messages.size() - keepCount;
        int nextUser = nextRoleIndex(messages, start, MsgRole.USER);
        if (nextUser >= 0) {
            start = nextUser;
        } else if (latestUser >= 0) {
            start = Math.min(start, latestUser);
        }
        if (start <= 0) {
            return new KeepResult(messages, 0);
        }
        return new KeepResult(new ArrayList<>(messages.subList(start, messages.size())), start);
    }

    private static List<Msg> dropOldestTurn(List<Msg> messages) {
        int firstUser = nextRoleIndex(messages, 0, MsgRole.USER);
        if (firstUser < 0) {
            return messages;
        }
        int nextUser = nextRoleIndex(messages, firstUser + 1, MsgRole.USER);
        if (nextUser < 0) {
            return messages;
        }
        return new ArrayList<>(messages.subList(nextUser, messages.size()));
    }

    private TruncateResult truncateTextMessages(List<Msg> messages, int budget) {
        int perMessageChars = Math.max(400, Math.min(8_000, budget * 2));
        List<Msg> result = new ArrayList<>(messages.size());
        boolean changed = false;
        for (Msg message : messages) {
            if (message == null || message.getRole() == MsgRole.SYSTEM) {
                result.add(message);
                continue;
            }
            List<ContentBlock> blocks = message.getContent();
            if (blocks == null || !blocks.stream().allMatch(TextBlock.class::isInstance)) {
                result.add(message);
                continue;
            }
            List<ContentBlock> rebuilt = new ArrayList<>(blocks.size());
            boolean messageChanged = false;
            for (ContentBlock block : blocks) {
                TextBlock text = (TextBlock) block;
                String value = text.getText() == null ? "" : text.getText();
                if (value.length() > perMessageChars) {
                    rebuilt.add(TextBlock.builder().text(clip(value, perMessageChars)).build());
                    messageChanged = true;
                } else {
                    rebuilt.add(block);
                }
            }
            if (messageChanged) {
                result.add(rebuildMessage(message, rebuilt));
                changed = true;
            } else {
                result.add(message);
            }
        }
        return new TruncateResult(result, changed);
    }

    private int effectiveBudgetTokens() {
        if (configuredBudgetTokens != null && configuredBudgetTokens > 0) {
            return configuredBudgetTokens;
        }
        int window = model == null ? 0 : model.getContextWindowSize();
        if (window > 0) {
            return Math.max(1, (int) Math.floor(window * contextWindowRatioPercent / 100.0));
        }
        return fallbackBudgetTokens;
    }

    private static int tokens(List<Msg> system, List<Msg> conversation) {
        return TokenCounterUtil.calculateToken(join(system, conversation));
    }

    private static TrimResult result(
            List<Msg> system,
            List<Msg> conversation,
            int toolPruned,
            int messagesDropped,
            boolean truncated,
            int before) {
        List<Msg> result = join(system, conversation);
        int after = TokenCounterUtil.calculateToken(result);
        return new TrimResult(result, toolPruned, messagesDropped, truncated, before, after);
    }

    private static void applyState(ReActAgent agent, RuntimeContext ctx, List<Msg> messages) {
        AgentState state = RuntimeContext.resolveAgentState(ctx, agent);
        if (state == null) {
            return;
        }
        List<Msg> conversation = splitSystem(messages).conversation();
        state.contextMutable().clear();
        state.contextMutable().addAll(conversation);
    }

    private static SplitMessages splitSystem(List<Msg> messages) {
        int index = 0;
        List<Msg> system = new ArrayList<>();
        while (index < messages.size() && messages.get(index) != null
                && messages.get(index).getRole() == MsgRole.SYSTEM) {
            system.add(messages.get(index));
            index++;
        }
        return new SplitMessages(system, new ArrayList<>(messages.subList(index, messages.size())));
    }

    private static List<Msg> join(List<Msg> first, List<Msg> second) {
        List<Msg> result = new ArrayList<>(first.size() + second.size());
        result.addAll(first);
        result.addAll(second);
        return result;
    }

    private static int lastRoleIndex(List<Msg> messages, MsgRole role) {
        for (int i = messages.size() - 1; i >= 0; i--) {
            if (messages.get(i) != null && messages.get(i).getRole() == role) {
                return i;
            }
        }
        return -1;
    }

    private static int nextRoleIndex(List<Msg> messages, int start, MsgRole role) {
        for (int i = Math.max(0, start); i < messages.size(); i++) {
            if (messages.get(i) != null && messages.get(i).getRole() == role) {
                return i;
            }
        }
        return -1;
    }

    private static Msg rebuildMessage(Msg message, List<ContentBlock> content) {
        return Msg.builderForRole(message.getRole())
                .id(message.getId())
                .name(message.getName())
                .content(content)
                .metadata(message.getMetadata())
                .timestamp(message.getTimestamp())
                .usage(message.getUsage())
                .build();
    }

    private static ToolResultBlock withPreview(ToolResultBlock block, String preview) {
        ToolResultBlock.Builder builder = ToolResultBlock.builder()
                .id(block.getId())
                .name(block.getName())
                .output(TextBlock.builder().text(preview).build())
                .metadata(block.getMetadata())
                .state(block.getState());
        if (block.getExecutionDetails() != null) {
            builder.executionDetails(block.getExecutionDetails());
        }
        return builder.build();
    }

    private static String toolResultText(ToolResultBlock block) {
        if (block.getOutput() == null) {
            return "";
        }
        StringBuilder text = new StringBuilder();
        for (ContentBlock output : block.getOutput()) {
            if (output instanceof TextBlock textBlock && textBlock.getText() != null) {
                text.append(textBlock.getText());
            }
        }
        return text.toString();
    }

    private static String preview(String text, int previewChars) {
        if (text.length() <= previewChars * 2) {
            return text;
        }
        int removed = text.length() - previewChars * 2;
        return text.substring(0, previewChars)
                + "\n\n[content trimmed: " + removed + " chars]\n\n"
                + text.substring(text.length() - previewChars);
    }

    private static String clip(String text, int maxChars) {
        if (text.length() <= maxChars) {
            return text;
        }
        return text.substring(0, maxChars) + "\n\n[content clipped]";
    }

    private static boolean isContextOverflow(Throwable error) {
        Throwable current = error;
        while (current != null) {
            String message = current.getMessage();
            if (message != null) {
                String lower = message.toLowerCase(Locale.ROOT);
                if (lower.contains("context_length_exceeded")
                        || lower.contains("maximum context")
                        || lower.contains("token limit")
                        || lower.contains("too many tokens")) {
                    return true;
                }
            }
            current = current.getCause();
        }
        return false;
    }

    record TrimResult(
            List<Msg> messages,
            int toolResultsPruned,
            int messagesDropped,
            boolean truncated,
            int tokensBefore,
            int tokensAfter) {

        boolean changed() {
            return toolResultsPruned > 0 || messagesDropped > 0 || truncated;
        }
    }

    private record SplitMessages(List<Msg> system, List<Msg> conversation) {
    }

    private record ToolPruneResult(List<Msg> messages, int count) {
    }

    private record KeepResult(List<Msg> messages, int dropped) {
    }

    private record TruncateResult(List<Msg> messages, boolean changed) {
    }
}

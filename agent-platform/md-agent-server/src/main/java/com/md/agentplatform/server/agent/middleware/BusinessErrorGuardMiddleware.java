package com.md.agentplatform.server.agent.middleware;

import io.agentscope.core.agent.Agent;
import io.agentscope.core.agent.RuntimeContext;
import io.agentscope.core.event.AgentEvent;
import io.agentscope.core.event.ToolResultEndEvent;
import io.agentscope.core.event.ToolResultTextDeltaEvent;
import io.agentscope.core.middleware.ActingInput;
import io.agentscope.core.middleware.MiddlewareBase;
import io.agentscope.core.message.ToolUseBlock;
import reactor.core.publisher.Flux;

import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Function;

/**
 * 限制“工具 HTTP 成功、业务 errcode 失败”后的连续自动重试。
 *
 * <p>部分 MCP / HTTP 工具把业务错误放在返回 JSON 的 {@code errcode} 中，框架看到的工具状态仍是
 * SUCCESS，模型便可能一轮接一轮重试。这里只识别该通用错误形态：同一 Agent 对同一工具业务失败
 * 达到 3 次（初始调用 + 2 次重试）即终止本轮，让上层收到明确失败，而不是无限占用执行时长。
 */
public class BusinessErrorGuardMiddleware implements MiddlewareBase {

    private static final String STATE_KEY = "md.guard.businessFailureCounts";
    private static final int MAX_FAILURES = 3;

    @Override
    public Flux<AgentEvent> onActing(
            Agent agent,
            RuntimeContext ctx,
            ActingInput input,
            Function<ActingInput, Flux<AgentEvent>> next) {
        if (agent == null || ctx == null) {
            return next.apply(input);
        }
        Map<String, String> toolNames = new ConcurrentHashMap<>();
        List<ToolUseBlock> calls = input == null || input.toolCalls() == null
                ? List.of() : input.toolCalls();
        for (ToolUseBlock call : calls) {
            if (call.getId() != null && call.getName() != null) {
                toolNames.put(call.getId(), call.getName());
            }
        }
        Map<String, StringBuilder> textById = new ConcurrentHashMap<>();
        Map<String, AtomicInteger> counts = counters(ctx);

        return next.apply(input).concatMap(event -> {
            if (event instanceof ToolResultTextDeltaEvent delta && delta.getDelta() != null) {
                textById.computeIfAbsent(delta.getToolCallId(), ignored -> new StringBuilder())
                        .append(delta.getDelta());
                return Flux.just(event);
            }
            if (!(event instanceof ToolResultEndEvent end)) {
                return Flux.just(event);
            }
            String callId = end.getToolCallId();
            String tool = toolNames.getOrDefault(callId, end.getToolCallName());
            String text = textById.getOrDefault(callId, new StringBuilder()).toString();
            textById.remove(callId);
            if (tool == null || tool.isBlank()) {
                return Flux.just(event);
            }
            String key = agent.getName() + "|" + tool;
            if (!hasBusinessError(text)) {
                counts.remove(key);
                return Flux.just(event);
            }
            int failures = counts.computeIfAbsent(key, ignored -> new AtomicInteger())
                    .incrementAndGet();
            if (failures >= MAX_FAILURES) {
                return Flux.just(event).concatWith(Flux.error(new BusinessRetryAbortedException(
                        tool, failures, briefError(text))));
            }
            return Flux.just(event);
        });
    }

    @SuppressWarnings("unchecked")
    private static Map<String, AtomicInteger> counters(RuntimeContext ctx) {
        Object existing = ctx.get(STATE_KEY);
        if (existing instanceof Map<?, ?> map) {
            return (Map<String, AtomicInteger>) map;
        }
        Map<String, AtomicInteger> created = new ConcurrentHashMap<>();
        ctx.put(STATE_KEY, created);
        return created;
    }

    static boolean hasBusinessError(String raw) {
        if (raw == null || raw.isBlank()) {
            return false;
        }
        String text = raw.replace("\\\"", "\"").replace(" ", "")
                .replace("\n", "").replace("\r", "");
        int at = text.indexOf("\"errcode\":");
        if (at < 0) {
            return false;
        }
        int start = at + "\"errcode\":".length();
        int end = start;
        while (end < text.length() && Character.isDigit(text.charAt(end))) {
            end += 1;
        }
        if (end == start) {
            return false;
        }
        try {
            return Long.parseLong(text.substring(start, end)) != 0L;
        } catch (NumberFormatException ignored) {
            return false;
        }
    }

    private static String briefError(String raw) {
        if (raw == null) return "";
        String compact = raw.replace("\\n", " ").replace("\n", " ")
                .replaceAll("\\s+", " ").trim();
        return compact.length() > 160 ? compact.substring(0, 160) + "…" : compact;
    }

    public static class BusinessRetryAbortedException extends RuntimeException {
        private final String tool;
        private final int failures;

        public BusinessRetryAbortedException(String tool, int failures, String reason) {
            super("工具 " + tool + " 连续业务失败 " + failures + " 次，已停止自动重试: " + reason);
            this.tool = tool;
            this.failures = failures;
        }

        public String tool() {
            return tool;
        }

        public int failures() {
            return failures;
        }
    }
}

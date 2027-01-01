package com.md.agentplatform.server.agent;

import com.md.agentplatform.server.trace.AgentTraceRegistry;
import io.agentscope.core.agent.RuntimeContext;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;
import reactor.core.publisher.Mono;

import java.time.Duration;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentMap;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * 平台托管的 Harness 子 Agent 生命周期账本。
 *
 * <p>框架允许后台子任务在父 Agent 产出最终消息后继续运行；本地任务的 TaskStatus 也没有
 * WAITING_APPROVAL，子 Agent 因权限确认暂停时会被错误记成 COMPLETED。对交互式主流程而言，
 * 这会让父 run 提前成功收口。本账本把父 run 派出的子会话登记为受管任务：
 *
 * <ul>
 *   <li>父 Agent 自身仍可继续执行其他动作；</li>
 *   <li>子 Agent 等确认时状态为 WAITING_APPROVAL，而不是完成；</li>
 *   <li>父 Agent 到达最终回答时，只要还有非终态子任务，就由屏障延迟收口；</li>
 *   <li>所有受管子任务终态后，父 Agent 再继续一轮并汇总结果。</li>
 * </ul>
 */
@Component
public class SubagentRunTracker {

    private static final Logger log = LoggerFactory.getLogger(SubagentRunTracker.class);
    public static final String ROOT_RUN_ID_ATTR = "md.subagent.rootRunId";
    public static final String ROOT_AGENT_ATTR = "md.subagent.rootAgent";
    public static final String ROOT_SESSION_ATTR = "md.subagent.rootSession";
    public static final String ROOT_TURN_ATTR = "md.subagent.rootTurn";
    public static final String CONTINUATION_ATTR = "md.subagent.parentContinuation";

    private static final long POLL_INTERVAL_MS = 100L;
    private static final long EXPIRY_GRACE_MS = 1_000L;
    private static final int MAX_RESULT_CHARS = 16_000;

    private final ConcurrentMap<String, ParentScope> parents = new ConcurrentHashMap<>();

    /**
     * 给顶层 Harness 调用绑定根身份。子 Agent 会复制 RuntimeContext，因此自动继承这组属性。
     */
    public void bindRootContext(
            RuntimeContext ctx, String agentName, String sessionId, String turnId) {
        if (ctx == null || isChildContext(ctx)) {
            return;
        }
        String runId = AgentTraceRegistry.peekRunId(ctx);
        log.debug("[SubagentTracker] bindRoot agent={} session={} runId={} childContext={}",
                agentName, sessionId, runId, isChildContext(ctx));
        if (runId == null || runId.isBlank()) {
            return;
        }
        ctx.put(ROOT_RUN_ID_ATTR, runId);
        ctx.put(ROOT_AGENT_ATTR, agentName);
        ctx.put(ROOT_SESSION_ATTR, sessionId);
        ctx.put(ROOT_TURN_ATTR,
                turnId == null || turnId.isBlank() ? "turn-" + runId : turnId);
        parents.computeIfAbsent(runId, ignored -> new ParentScope());
    }

    public boolean isChildContext(RuntimeContext ctx) {
        String sessionId = ctx == null ? null : ctx.getSessionId();
        return sessionId != null && sessionId.startsWith("sub-");
    }

    public String parentRunId(RuntimeContext ctx) {
        return ctx == null ? null : ctx.get(ROOT_RUN_ID_ATTR);
    }

    public String rootAgent(RuntimeContext ctx) {
        return ctx == null ? null : ctx.get(ROOT_AGENT_ATTR);
    }

    public String rootSession(RuntimeContext ctx) {
        return ctx == null ? null : ctx.get(ROOT_SESSION_ATTR);
    }

    public String rootTurn(RuntimeContext ctx) {
        return ctx == null ? null : ctx.get(ROOT_TURN_ATTR);
    }

    /** 后台派发结果里已经拿到子会话，但子 Agent 线程可能尚未真正进入 onAgent。 */
    public void markDispatched(
            String parentRunId, String childSessionId, String childAgent, String taskId) {
        if (blank(parentRunId) || blank(childSessionId)) {
            return;
        }
        ParentScope scope = parents.get(parentRunId);
        if (scope == null || scope.cancelled.get()) return;
        scope.children.computeIfAbsent(
                childSessionId,
                ignored -> new ChildState(childSessionId, childAgent, taskId));
    }

    public void markRunning(
            String parentRunId,
            String childSessionId,
            String childAgent,
            String executionRunId) {
        if (blank(parentRunId) || blank(childSessionId)) {
            return;
        }
        ParentScope scope = parents.get(parentRunId);
        if (scope == null || scope.cancelled.get()) return;
        scope.children.compute(childSessionId, (key, existing) -> {
            ChildState child = existing == null
                    ? new ChildState(childSessionId, childAgent, null) : existing;
            child.running(childAgent, executionRunId);
            return child;
        });
    }

    public void markWaiting(
            String parentRunId,
            String childSessionId,
            String childAgent,
            String confirmationId,
            long expiresAtMs) {
        if (blank(parentRunId) || blank(childSessionId)) {
            return;
        }
        ParentScope scope = parents.get(parentRunId);
        if (scope == null || scope.cancelled.get()) return;
        scope.children.compute(childSessionId, (key, existing) -> {
            ChildState child = existing == null
                    ? new ChildState(childSessionId, childAgent, null) : existing;
            child.waiting(childAgent, confirmationId, expiresAtMs);
            return child;
        });
    }

    public void finish(
            String parentRunId,
            String childSessionId,
            String childAgent,
            ChildStatus status,
            String result,
            String error) {
        if (blank(parentRunId) || blank(childSessionId) || status == null || !status.terminal()) {
            return;
        }
        ParentScope scope = parents.get(parentRunId);
        if (scope == null) return;
        scope.children.compute(childSessionId, (key, existing) -> {
            ChildState child = existing == null
                    ? new ChildState(childSessionId, childAgent, null) : existing;
            child.finish(status, result, error);
            return child;
        });
    }

    public Set<String> activeChildSessions(String parentRunId) {
        ParentScope scope = parentRunId == null ? null : parents.get(parentRunId);
        if (scope == null) {
            return Set.of();
        }
        refreshExpired(scope);
        Set<String> active = new LinkedHashSet<>();
        for (ChildState child : scope.children.values()) {
            if (!child.status().terminal()) {
                active.add(child.sessionId);
            }
        }
        return Set.copyOf(active);
    }

    /**
     * 父流程需要等待或消费的子会话：未终态，或虽已终态但父模型尚未收到结果。
     */
    public Set<String> pendingForParent(String parentRunId) {
        ParentScope scope = parentRunId == null ? null : parents.get(parentRunId);
        if (scope == null) {
            return Set.of();
        }
        refreshExpired(scope);
        Set<String> pending = new LinkedHashSet<>();
        for (ChildState child : scope.children.values()) {
            if (!child.status().terminal() || !child.parentNotified()) {
                pending.add(child.sessionId);
            }
        }
        return Set.copyOf(pending);
    }

    public boolean hasPendingForParent(String parentRunId) {
        return !pendingForParent(parentRunId).isEmpty();
    }

    /** 是否仍有真正运行中或等待确认的子任务，不包含“已终态但待父流程消费”的结果。 */
    public boolean hasActiveChildren(String parentRunId) {
        return !activeChildSessions(parentRunId).isEmpty();
    }

    /** 指定子会话是否正在等待人工确认。用于阻止父流程的辅助调用误覆盖等待态。 */
    public boolean isWaiting(String parentRunId, String childSessionId) {
        ParentScope scope = parentRunId == null ? null : parents.get(parentRunId);
        if (scope == null || blank(childSessionId)) {
            return false;
        }
        ChildState child = scope.children.get(childSessionId);
        return child != null && child.status() == ChildStatus.WAITING_APPROVAL;
    }

    /** 父模型已通过同步派发结果或 continuation 消费这些子会话。未终态子会话不受影响。 */
    public void acknowledge(String parentRunId, Set<String> childSessions) {
        ParentScope scope = parentRunId == null ? null : parents.get(parentRunId);
        if (scope == null || childSessions == null || childSessions.isEmpty()) {
            return;
        }
        for (String sessionId : childSessions) {
            ChildState child = scope.children.get(sessionId);
            if (child != null) {
                child.acknowledge();
            }
        }
    }

    /**
     * 等待指定批次全部终态。每 100ms 做一次无锁快照，不占用 SSE/Netty 线程。
     */
    public Mono<List<ChildOutcome>> awaitOutcomes(String parentRunId, Set<String> childSessions) {
        Set<String> expected = childSessions == null ? Set.of() : Set.copyOf(childSessions);
        return Mono.defer(() -> {
            ParentScope scope = parents.get(parentRunId);
            if (scope != null) {
                refreshExpired(scope);
            }
            if (scope == null || expected.isEmpty()) {
                return Mono.just(List.of());
            }
            List<ChildOutcome> outcomes = new ArrayList<>(expected.size());
            boolean allTerminal = true;
            for (String sessionId : expected) {
                ChildState child = scope.children.get(sessionId);
                if (child == null || !child.status().terminal()) {
                    allTerminal = false;
                    break;
                }
                outcomes.add(child.outcome());
            }
            if (allTerminal) {
                return Mono.just(List.copyOf(outcomes));
            }
            return Mono.delay(Duration.ofMillis(POLL_INTERVAL_MS))
                    .then(awaitOutcomes(parentRunId, expected));
        });
    }

    /** 父 run 取消时，把仍未终态的子任务统一标成取消，并返回完整结果供追踪。 */
    public List<ChildOutcome> cancelActive(String parentRunId, String reason) {
        ParentScope scope = parentRunId == null ? null : parents.get(parentRunId);
        if (scope == null) {
            return List.of();
        }
        scope.cancelled.set(true);
        List<ChildOutcome> cancelled = new ArrayList<>();
        for (ChildState child : scope.children.values()) {
            if (!child.status().terminal()) {
                child.finish(ChildStatus.CANCELLED, null,
                        blank(reason) ? "父 Agent 已停止" : reason);
            }
            cancelled.add(child.outcome());
        }
        return List.copyOf(cancelled);
    }

    public boolean isCancelled(String parentRunId) {
        ParentScope scope = parentRunId == null ? null : parents.get(parentRunId);
        return scope != null && scope.cancelled.get();
    }

    public List<ChildOutcome> outcomes(String parentRunId) {
        ParentScope scope = parentRunId == null ? null : parents.get(parentRunId);
        if (scope == null) {
            return List.of();
        }
        return scope.children.values().stream().map(ChildState::outcome).toList();
    }

    /** 父 run 的查询流最终结束或取消后清理账本，避免终态结果长期占用内存。 */
    public void release(String parentRunId) {
        if (parentRunId != null) {
            parents.remove(parentRunId);
        }
    }

    private void refreshExpired(ParentScope scope) {
        long now = System.currentTimeMillis();
        for (ChildState child : scope.children.values()) {
            child.expireIfNeeded(now);
        }
    }

    public enum ChildStatus {
        RUNNING,
        WAITING_APPROVAL,
        SUCCESS,
        FAILED,
        CANCELLED;

        public boolean terminal() {
            return this == SUCCESS || this == FAILED || this == CANCELLED;
        }
    }

    public record ChildOutcome(
            String sessionId,
            String agentName,
            String taskId,
            String executionRunId,
            ChildStatus status,
            String result,
            String error) {
    }

    private static final class ParentScope {
        private final ConcurrentMap<String, ChildState> children = new ConcurrentHashMap<>();
        private final AtomicBoolean cancelled = new AtomicBoolean();
    }

    private static final class ChildState {
        private final String sessionId;
        private volatile String agentName;
        private volatile String taskId;
        private volatile String executionRunId;
        private volatile ChildStatus status = ChildStatus.RUNNING;
        private volatile String confirmationId;
        private volatile long confirmationExpiresAtMs;
        private volatile String result;
        private volatile String error;
        private volatile boolean parentNotified;

        private ChildState(String sessionId, String agentName, String taskId) {
            this.sessionId = sessionId;
            this.agentName = agentName;
            this.taskId = taskId;
        }

        private synchronized void running(String agentName, String executionRunId) {
            if (!blank(agentName)) this.agentName = agentName;
            if (!blank(executionRunId)) this.executionRunId = executionRunId;
            this.status = ChildStatus.RUNNING;
            this.confirmationId = null;
            this.confirmationExpiresAtMs = 0L;
            this.result = null;
            this.error = null;
            this.parentNotified = false;
        }

        private synchronized void waiting(
                String agentName, String confirmationId, long expiresAtMs) {
            if (!blank(agentName)) this.agentName = agentName;
            this.status = ChildStatus.WAITING_APPROVAL;
            this.confirmationId = confirmationId;
            this.confirmationExpiresAtMs = expiresAtMs;
            this.parentNotified = false;
        }

        private synchronized void finish(
                ChildStatus terminal, String result, String error) {
            if (this.status.terminal()) {
                return;
            }
            this.status = terminal;
            this.result = clip(result);
            this.error = clip(error);
            this.confirmationId = null;
            this.confirmationExpiresAtMs = 0L;
        }

        private synchronized void acknowledge() {
            if (status.terminal()) {
                parentNotified = true;
            }
        }

        private boolean parentNotified() {
            return parentNotified;
        }

        private synchronized void expireIfNeeded(long nowMs) {
            if (status == ChildStatus.WAITING_APPROVAL
                    && confirmationExpiresAtMs > 0
                    && nowMs > confirmationExpiresAtMs + EXPIRY_GRACE_MS) {
                finish(ChildStatus.CANCELLED, null, "等待工具确认超时，子 Agent 已停止");
            }
        }

        private ChildStatus status() {
            return status;
        }

        private ChildOutcome outcome() {
            return new ChildOutcome(
                    sessionId, agentName, taskId, executionRunId, status, result, error);
        }
    }

    private static String clip(String value) {
        if (value == null || value.isBlank()) {
            return null;
        }
        String trimmed = value.trim();
        return trimmed.length() <= MAX_RESULT_CHARS
                ? trimmed
                : trimmed.substring(0, MAX_RESULT_CHARS) + "\n…（结果已截断）";
    }

    private static boolean blank(String value) {
        return value == null || value.isBlank();
    }
}

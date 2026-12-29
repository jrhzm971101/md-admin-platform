package com.md.agentplatform.server.runtime;

import com.md.agentplatform.model.runtime.entity.AgentRunExecutionEntity;
import com.md.agentplatform.server.config.AgentPlatformProperties;
import com.md.agentplatform.server.config.PlatformRuntimeProperties;
import com.md.agentplatform.server.trace.AgentTraceRegistry;
import com.md.agentplatform.server.trace.TraceRunIdGenerator;
import io.agentscope.core.agent.RuntimeContext;
import io.agentscope.core.event.AgentResultEvent;
import io.agentscope.core.message.GenerateReason;
import jakarta.annotation.PreDestroy;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;
import reactor.core.scheduler.Schedulers;

import java.time.Duration;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Supplier;

/**
 * Agent run 的平台级执行协调器。
 *
 * <p>它位于所有 {@code AgentManager.stream} 调用的外层，负责：
 * <ol>
 *   <li>采集 {@code (agent,user,session)} 并抢占 MySQL 活跃会话键；</li>
 *   <li>运行期间定时续租；</li>
 *   <li>在正常完成 / 异常 / 下游取消时，先完成状态收口，再向调用方发终止信号；</li>
 *   <li>租约确认丢失时通知调用方中断正在执行的 Agent。</li>
 * </ol>
 *
 * <p>使用 {@link Flux#usingWhen} 而不是简单 {@code doFinally}：后者不会等待异步清理完成，
 * 工作流下一节点可能在租约尚未释放时立即启动。{@code usingWhen} 的清理阶段会延迟
 * onComplete / onError / cancel 的最终传播，使“流结束”和“租约已释放”具有同一时序含义。
 */
@Component
public class AgentRunCoordinator {

    private static final Logger log = LoggerFactory.getLogger(AgentRunCoordinator.class);

    /** RuntimeContext 标记：本次调用是审批恢复，必须复用该 runId，而不是重新抢占会话。 */
    public static final String RESUME_RUN_ID_ATTR = "md.runtime.resumeRunId";

    private final AgentRunExecutionStore store;
    private final AgentPlatformProperties properties;
    private final AgentInstanceId instanceId;
    private final PlatformRuntimeProperties runtimeProperties;
    private final ScheduledExecutorService heartbeatScheduler;

    public AgentRunCoordinator(
            AgentRunExecutionStore store,
            AgentPlatformProperties properties,
            AgentInstanceId instanceId) {
        this(store, properties, instanceId, null);
    }

    @Autowired
    public AgentRunCoordinator(
            AgentRunExecutionStore store,
            AgentPlatformProperties properties,
            AgentInstanceId instanceId,
            PlatformRuntimeProperties runtimeProperties) {
        this.store = store;
        this.properties = properties;
        this.instanceId = instanceId;
        this.runtimeProperties = runtimeProperties;
        this.heartbeatScheduler = Executors.newScheduledThreadPool(2, runnable -> {
            Thread thread = new Thread(runnable, "agent-run-heartbeat");
            thread.setDaemon(true);
            return thread;
        });
    }

    /**
     * 包裹一次 Agent 事件流。
     *
     * @param leaseLost 当前 owner 确认失去租约时触发，调用方据此中断本地执行
     */
    public <T> Flux<T> execute(
            String agentName,
            RuntimeContext ctx,
            Supplier<Flux<T>> streamFactory,
            Runnable leaseLost) {
        return execute(agentName, ctx, streamFactory, leaseLost, leaseLost);
    }

    public <T> Flux<T> execute(
            String agentName,
            RuntimeContext ctx,
            Supplier<Flux<T>> streamFactory,
            Runnable leaseLost,
            Runnable cancelRequested) {
        AtomicBoolean waitingApproval = new AtomicBoolean();
        return Flux.usingWhen(
                Mono.fromCallable(() -> acquire(agentName, ctx))
                        .subscribeOn(Schedulers.boundedElastic()),
                lease -> runWithLease(
                        lease, ctx, streamFactory, leaseLost, cancelRequested, waitingApproval),
                lease -> cleanupDone(lease, waitingApproval),
                (lease, error) -> cleanupFailed(lease, error),
                lease -> cleanupCancelled(lease));
    }

    /**
     * 审批确认后恢复同一条等待中的 run。
     *
     * <p>不重新抢占会话，而是把原 WAITING_APPROVAL 记录原地推进回 RUNNING。
     * 这样 runId、链路与执行记录都是连续的，也不会出现“旧 run 已 DONE、恢复另起一条”的假成功。
     */
    public <T> Flux<T> resume(
            String agentName,
            RuntimeContext ctx,
            String resumeRunId,
            Supplier<Flux<T>> streamFactory,
            Runnable leaseLost,
            Runnable cancelRequested) {
        AtomicBoolean waitingApproval = new AtomicBoolean();
        return Flux.usingWhen(
                Mono.fromCallable(() -> resumeLease(agentName, ctx, resumeRunId))
                        .subscribeOn(Schedulers.boundedElastic()),
                lease -> runWithLease(
                        lease, ctx, streamFactory, leaseLost, cancelRequested, waitingApproval),
                lease -> cleanupDone(lease, waitingApproval),
                (lease, error) -> cleanupFailed(lease, error),
                lease -> cleanupCancelled(lease));
    }

    /**
     * 包装一次 Mono 型调用。
     *
     * <p>不能把 Mono 转成 Flux 再取 first：first 会对上游发出 cancel，
     * 协调器会因此把正常成功的调用收口成 CANCELLED。Mono 入口必须使用自己的 usingWhen。
     */
    public <T> Mono<T> executeMono(
            String agentName,
            RuntimeContext ctx,
            Supplier<Mono<T>> callFactory,
            Runnable leaseLost) {
        return executeMono(agentName, ctx, callFactory, leaseLost, leaseLost);
    }

    public <T> Mono<T> executeMono(
            String agentName,
            RuntimeContext ctx,
            Supplier<Mono<T>> callFactory,
            Runnable leaseLost,
            Runnable cancelRequested) {
        return Mono.usingWhen(
                Mono.fromCallable(() -> acquire(agentName, ctx))
                        .subscribeOn(Schedulers.boundedElastic()),
                lease -> runMonoWithLease(lease, ctx, callFactory, leaseLost, cancelRequested),
                lease -> cleanupDone(lease, new AtomicBoolean()),
                (lease, error) -> cleanupFailed(lease, error),
                lease -> cleanupCancelled(lease));
    }

    private <T> Flux<T> runWithLease(
            AgentRunExecutionEntity lease,
            RuntimeContext ctx,
            Supplier<Flux<T>> streamFactory,
            Runnable leaseLost,
            Runnable cancelRequested,
            AtomicBoolean waitingApproval) {
        AtomicBoolean terminating = new AtomicBoolean();
        AtomicBoolean leaseLossHandled = new AtomicBoolean();
        AtomicBoolean cancelHandled = new AtomicBoolean();
        long intervalMs = heartbeatIntervalMs();
        ScheduledFuture<?> heartbeat = heartbeatScheduler.scheduleAtFixedRate(
                () -> renewLease(lease, ctx, intervalMs, terminating, leaseLossHandled, leaseLost),
                intervalMs,
                intervalMs,
                TimeUnit.MILLISECONDS);
        long cancelPollMs = cancelPollIntervalMs();
        ScheduledFuture<?> cancelPoll = heartbeatScheduler.scheduleAtFixedRate(
                () -> pollCancellation(lease, terminating, cancelHandled, cancelRequested),
                cancelPollMs,
                cancelPollMs,
                TimeUnit.MILLISECONDS);

        return Flux.defer(streamFactory)
                .doOnNext(event -> trackApprovalPause(event, waitingApproval))
                .doFinally(signal -> {
                    // 先阻止心跳再次触发，再进入 usingWhen 的异步收尾。
                    terminating.set(true);
                    heartbeat.cancel(false);
                    cancelPoll.cancel(false);
                });
    }

    private <T> Mono<T> runMonoWithLease(
            AgentRunExecutionEntity lease,
            RuntimeContext ctx,
            Supplier<Mono<T>> callFactory,
            Runnable leaseLost,
            Runnable cancelRequested) {
        AtomicBoolean terminating = new AtomicBoolean();
        AtomicBoolean leaseLossHandled = new AtomicBoolean();
        AtomicBoolean cancelHandled = new AtomicBoolean();
        long intervalMs = heartbeatIntervalMs();
        ScheduledFuture<?> heartbeat = heartbeatScheduler.scheduleAtFixedRate(
                () -> renewLease(lease, ctx, intervalMs, terminating, leaseLossHandled, leaseLost),
                intervalMs,
                intervalMs,
                TimeUnit.MILLISECONDS);
        long cancelPollMs = cancelPollIntervalMs();
        ScheduledFuture<?> cancelPoll = heartbeatScheduler.scheduleAtFixedRate(
                () -> pollCancellation(lease, terminating, cancelHandled, cancelRequested),
                cancelPollMs,
                cancelPollMs,
                TimeUnit.MILLISECONDS);

        return Mono.defer(callFactory)
                .doFinally(signal -> {
                    terminating.set(true);
                    heartbeat.cancel(false);
                    cancelPoll.cancel(false);
                });
    }

    private AgentRunExecutionEntity acquire(String agentName, RuntimeContext ctx) {
        if (ctx == null) {
            throw new IllegalArgumentException("RuntimeContext 不能为空");
        }
        String userId = required(ctx.getUserId(), "userId");
        String sessionId = required(ctx.getSessionId(), "sessionId");
        String runId = AgentTraceRegistry.peekRunId(ctx);
        if (runId == null || runId.isBlank()) {
            runId = TraceRunIdGenerator.next();
            AgentTraceRegistry.attachRunId(ctx, runId);
        }

        long now = System.currentTimeMillis();
        AgentRunExecutionEntity candidate = AgentRunExecutionEntity.start(
                runId,
                agentName,
                userId,
                sessionId,
                instanceId.value(),
                null,
                now,
                now + leaseDurationMs());
        AgentRunExecutionEntity acquired = store.acquire(candidate);
        log.info("[RunExecution] 已抢占 run={} agent={} user={} session={} owner={} leaseUntil={}",
                acquired.getRunId(), acquired.getAgentName(), acquired.getUserId(),
                acquired.getSessionId(), acquired.getOwnerInstance(), acquired.getLeaseExpiresAtMs());
        return acquired;
    }

    private AgentRunExecutionEntity resumeLease(
            String agentName, RuntimeContext ctx, String resumeRunId) {
        if (ctx == null) {
            throw new IllegalArgumentException("RuntimeContext 不能为空");
        }
        if (resumeRunId == null || resumeRunId.isBlank()) {
            throw new IllegalArgumentException("resumeRunId 不能为空");
        }
        required(ctx.getUserId(), "userId");
        required(ctx.getSessionId(), "sessionId");
        AgentTraceRegistry.attachRunId(ctx, resumeRunId);
        long now = System.currentTimeMillis();
        AgentRunExecutionEntity resumed = store.resume(
                resumeRunId,
                instanceId.value(),
                now,
                now + leaseDurationMs());
        if (resumed == null) {
            throw new IllegalStateException(
                    "run 无法恢复：不存在、已结束或不再处于等待确认状态: " + resumeRunId);
        }
        log.info("[RunExecution] 已恢复等待确认的 run={} agent={} user={} session={} owner={}",
                resumed.getRunId(), agentName, resumed.getUserId(), resumed.getSessionId(),
                resumed.getOwnerInstance());
        return resumed;
    }

    private void renewLease(
            AgentRunExecutionEntity lease,
            RuntimeContext ctx,
            long intervalMs,
            AtomicBoolean terminating,
            AtomicBoolean leaseLossHandled,
            Runnable leaseLost) {
        if (terminating.get()) {
            return;
        }
        long now = System.currentTimeMillis();
        try {
            boolean renewed = store.renewLease(
                    lease.getRunId(),
                    lease.getOwnerInstance(),
                    now,
                    now + Math.max(intervalMs * 3L, leaseDurationMs()));
            if (!renewed && terminating.compareAndSet(false, true)) {
                log.warn("[RunExecution] 租约已丢失，停止本地执行 run={} owner={}",
                        lease.getRunId(), lease.getOwnerInstance());
                if (leaseLossHandled.compareAndSet(false, true)) {
                    try {
                        leaseLost.run();
                    } catch (Exception e) {
                        log.error("[RunExecution] 租约丢失后中断 Agent 失败 run={}", lease.getRunId(), e);
                    }
                }
            }
        } catch (Exception e) {
            // 偶发数据库异常不立刻中断业务；下一次心跳仍可恢复。租约真正过期后，
            // 新副本会通过唯一键 + 过期回收接管，届时本 owner 的续租会返回 0。
            log.warn("[RunExecution] 心跳失败 run={} owner={} err={}",
                    lease.getRunId(), lease.getOwnerInstance(), e.getMessage());
        }
    }

    private Mono<Void> cleanupDone(
            AgentRunExecutionEntity lease, AtomicBoolean waitingApproval) {
        return cleanup(lease, () -> {
            long now = System.currentTimeMillis();
            if (store.isCancelRequested(lease.getRunId(), lease.getOwnerInstance())) {
                return store.markCancelled(lease.getRunId(), lease.getOwnerInstance(), now,
                        "执行方已按用户请求停止");
            }
            if (waitingApproval.get()) {
                boolean paused = store.waitForApproval(
                        lease.getRunId(),
                        lease.getOwnerInstance(),
                        now,
                        now + approvalWaitLeaseMs());
                if (paused) {
                    return true;
                }
                // waitForApproval 与取消请求并发时乐观锁可能失败；再确认一次取消态，
                // 避免 CANCEL_REQUESTED 停在没有后续心跳的暂停边界上。
                if (store.isCancelRequested(lease.getRunId(), lease.getOwnerInstance())) {
                    return store.markCancelled(lease.getRunId(), lease.getOwnerInstance(), now,
                            "执行方已按用户请求停止");
                }
                return false;
            }
            return store.markDone(lease.getRunId(), lease.getOwnerInstance(), now);
        });
    }

    /**
     * 只认主 Agent 自己的 PERMISSION_ASKING 结果。Harness 会把子 Agent 的结果转发到父流，
     * 子 Agent 等确认不能把仍在继续执行的父 run 错标为等待态。
     */
    private static void trackApprovalPause(Object event, AtomicBoolean waitingApproval) {
        if (!(event instanceof AgentResultEvent result)
                || (result.getSource() != null && !result.getSource().isBlank())) {
            return;
        }
        waitingApproval.set(
                result.getResult() != null
                        && result.getResult().getGenerateReason() == GenerateReason.PERMISSION_ASKING);
    }

    private Mono<Void> cleanupFailed(AgentRunExecutionEntity lease, Throwable error) {
        String code = error == null ? "RUN_FAILED" : error.getClass().getSimpleName();
        String message = error == null || error.getMessage() == null
                ? "Agent 执行异常"
                : error.getMessage();
        return cleanup(lease, () -> {
            long now = System.currentTimeMillis();
            return store.isCancelRequested(lease.getRunId(), lease.getOwnerInstance())
                    ? store.markCancelled(lease.getRunId(), lease.getOwnerInstance(), now,
                            "执行方已按用户请求停止")
                    : store.markFailed(lease.getRunId(), lease.getOwnerInstance(), now, code, message);
        });
    }

    private Mono<Void> cleanupCancelled(AgentRunExecutionEntity lease) {
        return cleanup(lease, () -> store.markCancelled(
                lease.getRunId(), lease.getOwnerInstance(), System.currentTimeMillis(),
                "下游订阅已取消"));
    }

    private Mono<Void> cleanup(AgentRunExecutionEntity lease, Supplier<Boolean> action) {
        return Mono.fromCallable(action::get)
                .subscribeOn(Schedulers.boundedElastic())
                .doOnNext(updated -> {
                    if (updated) {
                        log.info("[RunExecution] 已释放 run={} owner={}", lease.getRunId(), lease.getOwnerInstance());
                    } else {
                        // 不把收尾失败传导给用户：执行已经结束，租约可由过期回收兜底。
                        log.warn("[RunExecution] 收尾未更新（owner 已变化或记录已终态） run={} owner={}",
                                lease.getRunId(), lease.getOwnerInstance());
                    }
                })
                .onErrorResume(e -> {
                    log.error("[RunExecution] 收尾失败，等待租约过期回收 run={} owner={}",
                            lease.getRunId(), lease.getOwnerInstance(), e);
                    return Mono.empty();
                })
                .then();
    }

    private long leaseDurationMs() {
        return Math.max(1_000L, properties.getRunLeaseMs());
    }

    private long heartbeatIntervalMs() {
        long lease = leaseDurationMs();
        long configured = Math.max(100L, properties.getRunHeartbeatMs());
        return Math.max(100L, Math.min(configured, lease / 2L));
    }

    private long cancelPollIntervalMs() {
        long configured = properties.getRunCancelPollMs();
        return Math.max(100L, Math.min(configured <= 0 ? 1_000L : configured, 1_000L));
    }

    private long approvalWaitLeaseMs() {
        Duration ttl = runtimeProperties == null
                ? Duration.ofMinutes(10)
                : runtimeProperties.getChat().getPendingConfirmationTtl();
        long ttlMs = ttl == null || ttl.isNegative() || ttl.isZero()
                ? Duration.ofMinutes(10).toMillis()
                : ttl.toMillis();
        // 多留一个正常租约窗口，覆盖确认消费与后台恢复任务启动之间的短暂间隙。
        return Math.max(leaseDurationMs(), ttlMs + leaseDurationMs());
    }

    private void pollCancellation(
            AgentRunExecutionEntity lease,
            AtomicBoolean terminating,
            AtomicBoolean cancelHandled,
            Runnable cancelRequested) {
        if (terminating.get() || cancelHandled.get()) {
            return;
        }
        try {
            if (!store.isCancelRequested(lease.getRunId(), lease.getOwnerInstance())) {
                return;
            }
            if (cancelHandled.compareAndSet(false, true)) {
                log.info("[RunExecution] 收到取消请求，中断本地 Agent run={} owner={}",
                        lease.getRunId(), lease.getOwnerInstance());
                cancelRequested.run();
            }
        } catch (Exception e) {
            cancelHandled.set(false);
            log.warn("[RunExecution] 取消轮询失败 run={} owner={} err={}",
                    lease.getRunId(), lease.getOwnerInstance(), e.getMessage());
        }
    }

    private static String required(String value, String name) {
        if (value == null || value.isBlank()) {
            throw new IllegalArgumentException("RuntimeContext." + name + " 不能为空");
        }
        return value.trim();
    }

    @PreDestroy
    public void shutdown() {
        heartbeatScheduler.shutdownNow();
        try {
            heartbeatScheduler.awaitTermination(3, TimeUnit.SECONDS);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }
}

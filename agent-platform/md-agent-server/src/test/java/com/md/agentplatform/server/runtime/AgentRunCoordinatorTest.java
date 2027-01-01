package com.md.agentplatform.server.runtime;

import com.md.agentplatform.model.runtime.entity.AgentRunExecutionEntity;
import com.md.agentplatform.model.runtime.model.AgentRunExecutionStatus;
import com.md.agentplatform.server.config.AgentPlatformProperties;
import com.md.agentplatform.server.trace.AgentTraceRegistry;
import com.md.agentplatform.server.trace.TraceRunIdGenerator;
import io.agentscope.core.agent.RuntimeContext;
import io.agentscope.core.event.AgentEvent;
import io.agentscope.core.event.AgentResultEvent;
import io.agentscope.core.message.GenerateReason;
import io.agentscope.core.message.Msg;
import io.agentscope.core.message.MsgRole;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import reactor.core.Disposable;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Sinks;

import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class AgentRunCoordinatorTest {

    private InMemoryExecutionStore store;
    private AgentPlatformProperties properties;
    private AgentRunCoordinator coordinator;

    @BeforeEach
    void setUp() {
        store = new InMemoryExecutionStore();
        properties = new AgentPlatformProperties();
        properties.setInstanceId("test-owner");
        properties.setRunLeaseMs(30_000);
        properties.setRunHeartbeatMs(10_000);
        properties.setRunCancelPollMs(100);
        coordinator = new AgentRunCoordinator(store, properties, new AgentInstanceId(properties));
    }

    @AfterEach
    void tearDown() {
        coordinator.shutdown();
    }

    @Test
    void completionReleasesLeaseWithoutHoldingNextTurn() {
        String runId = TraceRunIdGenerator.next();
        RuntimeContext ctx = context(runId, "user-1", "session-1");

        List<AgentEvent> events = coordinator.execute(
                        "agent-1",
                        ctx,
                        () -> Flux.<AgentEvent>just(new AgentResultEvent(msg("完成"))),
                        () -> {
                        })
                .collectList()
                .block();

        assertEquals(1, events.size());
        assertTrue(store.active().isEmpty(), "流结束时租约必须先释放");
        assertEquals(AgentRunExecutionStatus.DONE, store.status(runId));
        assertEquals("test-owner", store.owner(runId));
        assertEquals("user-1", store.user(runId));
        assertEquals("session-1", store.session(runId));
    }

    @Test
    void permissionAskingKeepsRunWaitingAndApprovalResumesTheSameRun() {
        String runId = TraceRunIdGenerator.next();

        List<AgentEvent> paused = coordinator.execute(
                        "agent-1",
                        context(runId, "user-1", "session-1"),
                        () -> Flux.<AgentEvent>just(new AgentResultEvent(
                                msg("等待工具确认")
                                        .withGenerateReason(GenerateReason.PERMISSION_ASKING))),
                        () -> {
                        })
                .collectList()
                .block();

        assertEquals(1, paused.size());
        assertEquals(AgentRunExecutionStatus.WAITING_APPROVAL, store.status(runId));
        assertTrue(store.active().containsKey(store.find(runId).getActiveSessionKey()),
                "等待审批期间仍要占用会话，但不能提前收口为 DONE");

        List<AgentEvent> resumed = coordinator.resume(
                        "agent-1",
                        context(runId, "user-1", "session-1"),
                        runId,
                        () -> Flux.<AgentEvent>just(new AgentResultEvent(msg("已完成"))),
                        () -> {
                        },
                        () -> {
                        })
                .collectList()
                .block();

        assertEquals(1, resumed.size());
        assertEquals(AgentRunExecutionStatus.DONE, store.status(runId));
        assertTrue(store.active().isEmpty());
    }

    @Test
    void monoCompletionIsDoneNotCancelled() {
        String runId = TraceRunIdGenerator.next();

        String result = coordinator.executeMono(
                        "agent-1",
                        context(runId, "user-1", "session-1"),
                        () -> reactor.core.publisher.Mono.just("ok"),
                        () -> {
                        })
                .block();

        assertEquals("ok", result);
        assertEquals(AgentRunExecutionStatus.DONE, store.status(runId));
        assertTrue(store.active().isEmpty());
    }

    @Test
    void sameSessionCanStartAgainAfterFirstRunFinishes() {
        List<AgentEvent> firstEvents = coordinator.execute(
                        "agent-1",
                        context(TraceRunIdGenerator.next(), "user-1", "session-1"),
                        () -> Flux.<AgentEvent>just(new AgentResultEvent(msg("完成"))),
                        () -> {
                        })
                .collectList()
                .block();
        assertEquals(1, firstEvents.size());

        // 第一条已经完成并释放，此时同会话可以再次启动。
        String duplicateRunId = TraceRunIdGenerator.next();
        List<AgentEvent> secondEvents = coordinator.execute(
                        "agent-1",
                        context(duplicateRunId, "user-1", "session-1"),
                        () -> Flux.<AgentEvent>just(new AgentResultEvent(msg("第二轮"))),
                        () -> {
                        })
                .collectList()
                .block();

        assertEquals(1, secondEvents.size());
        assertEquals(AgentRunExecutionStatus.DONE, store.status(duplicateRunId));
    }

    @Test
    void concurrentSameSessionRejectsSecondBeforeFirstFinishes() throws Exception {
        CountDownLatch acquired = new CountDownLatch(1);
        store.afterAcquire = acquired::countDown;
        Sinks.Many<AgentEvent> firstSink = Sinks.many().unicast().onBackpressureBuffer();

        Flux<AgentEvent> first = coordinator.execute(
                "agent-1",
                context(TraceRunIdGenerator.next(), "user-1", "session-1"),
                firstSink::asFlux,
                () -> {
                });
        Disposable subscription = first.subscribe();
        assertTrue(acquired.await(1, TimeUnit.SECONDS));

        RunAlreadyActiveException conflict = assertThrows(RunAlreadyActiveException.class, () ->
                coordinator.execute(
                                "agent-1",
                                context(TraceRunIdGenerator.next(), "user-1", "session-1"),
                                () -> Flux.<AgentEvent>just(new AgentResultEvent(msg("不应执行"))),
                                () -> {
                                })
                        .collectList()
                        .block());
        assertTrue(conflict.getMessage().contains(RunAlreadyActiveException.CODE));

        firstSink.tryEmitNext(new AgentResultEvent(msg("完成")));
        firstSink.tryEmitComplete();
        long deadline = System.currentTimeMillis() + 2_000L;
        while (!store.active().isEmpty() && System.currentTimeMillis() < deadline) {
            Thread.sleep(20L);
        }
        subscription.dispose();
        assertTrue(store.active().isEmpty());
    }

    @Test
    void failureIsPersistedAndLeaseIsReleased() {
        String runId = TraceRunIdGenerator.next();

        IllegalStateException failure = assertThrows(IllegalStateException.class, () ->
                coordinator.execute(
                                "agent-1",
                                context(runId, "user-1", "session-1"),
                                () -> Flux.error(new IllegalStateException("模型超时")),
                                () -> {
                                })
                        .collectList()
                        .block());

        assertEquals("模型超时", failure.getMessage());
        assertEquals(AgentRunExecutionStatus.FAILED, store.status(runId));
        assertEquals("IllegalStateException", store.errorCode(runId));
        assertEquals("模型超时", store.errorMessage(runId));
        assertTrue(store.active().isEmpty());
    }

    @Test
    void downstreamCancellationPersistsCancelledAndReleasesLease() throws Exception {
        String runId = TraceRunIdGenerator.next();
        CountDownLatch acquired = new CountDownLatch(1);
        CountDownLatch subscribed = new CountDownLatch(1);
        CountDownLatch terminated = new CountDownLatch(1);
        store.afterAcquire = acquired::countDown;
        store.afterTerminal = terminated::countDown;

        Disposable subscription = coordinator.execute(
                        "agent-1",
                        context(runId, "user-1", "session-1"),
                        () -> Flux.<AgentEvent>never().doOnSubscribe(
                                ignored -> subscribed.countDown()),
                        () -> {
                        })
                .subscribe();
        assertTrue(acquired.await(1, TimeUnit.SECONDS));
        assertTrue(subscribed.await(1, TimeUnit.SECONDS),
                "必须先确认内部执行流已订阅，再模拟下游取消");
        subscription.dispose();

        // boundedElastic 在完整测试集里可能被大量并发测试占满；这里是验证“最终收尾”，
        // 给异步清理留足调度时间，避免把测试机负载误报成租约泄漏。
        assertTrue(terminated.await(10, TimeUnit.SECONDS));
        assertEquals(AgentRunExecutionStatus.CANCELLED, store.status(runId));
        assertTrue(store.active().isEmpty());
    }

    @Test
    void durableCancelRequestInterruptsOwnerAndEndsAsCancelled() throws Exception {
        String runId = TraceRunIdGenerator.next();
        CountDownLatch acquired = new CountDownLatch(1);
        CountDownLatch interrupted = new CountDownLatch(1);
        CountDownLatch terminated = new CountDownLatch(1);
        store.afterAcquire = acquired::countDown;
        store.afterTerminal = terminated::countDown;
        Sinks.Many<AgentEvent> sink = Sinks.many().unicast().onBackpressureBuffer();

        Flux<AgentEvent> stream = coordinator.execute(
                "agent-1",
                context(runId, "user-1", "session-1"),
                sink::asFlux,
                () -> {
                },
                interrupted::countDown);
        Disposable subscription = stream.subscribe();
        assertTrue(acquired.await(1, TimeUnit.SECONDS));

        assertTrue(store.requestCancel(runId, "user-1", "用户点击停止", System.currentTimeMillis()));
        assertTrue(interrupted.await(2, TimeUnit.SECONDS));

        // 模拟框架 interrupt 后事件流结束。
        sink.tryEmitComplete();
        assertTrue(terminated.await(2, TimeUnit.SECONDS));
        assertEquals(AgentRunExecutionStatus.CANCELLED, store.status(runId));
        assertTrue(store.active().isEmpty());
        subscription.dispose();
    }

    private static RuntimeContext context(String runId, String userId, String sessionId) {
        return RuntimeContext.builder()
                .userId(userId)
                .sessionId(sessionId)
                .put(AgentTraceRegistry.RUN_ID_ATTR, runId)
                .build();
    }

    private static Msg msg(String text) {
        return Msg.builder().role(MsgRole.ASSISTANT).textContent(text).build();
    }

    /**
     * 内存版唯一键存储：行为刻意与 MySQL 保持一致 —— 活跃键只能有一个，终态清除活跃键。
     */
    private static final class InMemoryExecutionStore implements AgentRunExecutionStore {

        private final Map<String, AgentRunExecutionEntity> byRunId = new ConcurrentHashMap<>();
        private final Map<String, String> activeBySession = new ConcurrentHashMap<>();
        private volatile Runnable afterAcquire = () -> {
        };
        private volatile Runnable afterTerminal = () -> {
        };

        @Override
        public AgentRunExecutionEntity acquire(AgentRunExecutionEntity candidate) {
            String existingRunId = activeBySession.putIfAbsent(
                    candidate.getActiveSessionKey(), candidate.getRunId());
            if (existingRunId != null) {
                AgentRunExecutionEntity active = byRunId.get(existingRunId);
                throw new RunAlreadyActiveException(
                        active.getAgentName(), active.getUserId(), active.getSessionId(),
                        active.getRunId(), active.getStatus(), active.getOwnerInstance(),
                        active.getLeaseExpiresAtMs());
            }
            byRunId.put(candidate.getRunId(), candidate);
            afterAcquire.run();
            return candidate;
        }

        @Override
        public AgentRunExecutionEntity find(String runId) {
            return byRunId.get(runId);
        }

        @Override
        public AgentRunExecutionEntity findActiveBySessionKey(String activeSessionKey) {
            String runId = activeBySession.get(activeSessionKey);
            return runId == null ? null : byRunId.get(runId);
        }

        @Override
        public boolean requestCancel(String runId, String requestedBy, String reason, long nowMs) {
            AgentRunExecutionEntity current = byRunId.get(runId);
            if (current == null || current.terminal()
                    || current.statusAsEnum() == AgentRunExecutionStatus.CANCEL_REQUESTED) {
                return false;
            }
            current.requestCancel(requestedBy, reason, nowMs);
            return true;
        }

        @Override
        public boolean isCancelRequested(String runId, String ownerInstance) {
            AgentRunExecutionEntity current = byRunId.get(runId);
            return current != null
                    && ownerInstance.equals(current.getOwnerInstance())
                    && current.statusAsEnum() == AgentRunExecutionStatus.CANCEL_REQUESTED;
        }

        @Override
        public boolean renewLease(String runId, String ownerInstance, long nowMs, long leaseExpiresAtMs) {
            AgentRunExecutionEntity current = byRunId.get(runId);
            if (current == null || !ownerInstance.equals(current.getOwnerInstance()) || current.terminal()) {
                return false;
            }
            current.renewLease(nowMs, leaseExpiresAtMs);
            return true;
        }

        @Override
        public boolean markDone(String runId, String ownerInstance, long nowMs) {
            return finish(runId, ownerInstance, current -> current.markDone(nowMs));
        }

        @Override
        public boolean waitForApproval(
                String runId, String ownerInstance, long nowMs, long leaseExpiresAtMs) {
            AgentRunExecutionEntity current = byRunId.get(runId);
            if (current == null || !ownerInstance.equals(current.getOwnerInstance())
                    || current.terminal()) {
                return false;
            }
            if (current.statusAsEnum() == AgentRunExecutionStatus.WAITING_APPROVAL) {
                return true;
            }
            current.waitForApproval(nowMs, leaseExpiresAtMs);
            return true;
        }

        @Override
        public AgentRunExecutionEntity resume(
                String runId, String ownerInstance, long nowMs, long leaseExpiresAtMs) {
            AgentRunExecutionEntity current = byRunId.get(runId);
            if (current == null
                    || current.statusAsEnum() != AgentRunExecutionStatus.WAITING_APPROVAL) {
                return null;
            }
            current.resume(nowMs, leaseExpiresAtMs, ownerInstance);
            return current;
        }

        @Override
        public boolean markFailed(String runId, String ownerInstance, long nowMs,
                                  String errorCode, String errorMessage) {
            return finish(runId, ownerInstance,
                    current -> current.markFailed(nowMs, errorCode, errorMessage));
        }

        @Override
        public boolean markCancelled(String runId, String ownerInstance, long nowMs, String reason) {
            return finish(runId, ownerInstance, current -> {
                if (current.statusAsEnum() != AgentRunExecutionStatus.CANCEL_REQUESTED) {
                    current.requestCancel("downstream", reason, nowMs);
                }
                current.markCancelled(nowMs, reason);
            });
        }

        private boolean finish(
                String runId,
                String ownerInstance,
                java.util.function.Consumer<AgentRunExecutionEntity> mutation) {
            AgentRunExecutionEntity current = byRunId.get(runId);
            if (current == null || !ownerInstance.equals(current.getOwnerInstance()) || current.terminal()) {
                return false;
            }
            mutation.accept(current);
            activeBySession.remove(current.getSessionHash(), runId);
            afterTerminal.run();
            return true;
        }

        Map<String, String> active() {
            return activeBySession;
        }

        AgentRunExecutionStatus status(String runId) {
            return byRunId.get(runId).statusAsEnum();
        }

        String owner(String runId) {
            return byRunId.get(runId).getOwnerInstance();
        }

        String user(String runId) {
            return byRunId.get(runId).getUserId();
        }

        String session(String runId) {
            return byRunId.get(runId).getSessionId();
        }

        String errorCode(String runId) {
            return byRunId.get(runId).getErrorCode();
        }

        String errorMessage(String runId) {
            return byRunId.get(runId).getErrorMessage();
        }
    }
}

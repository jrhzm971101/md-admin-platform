package com.md.agentplatform.server.chat;

import com.md.agentplatform.model.chat.response.ChatStreamEvent;
import jakarta.annotation.PreDestroy;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import reactor.core.Disposable;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Sinks;
import reactor.core.scheduler.Schedulers;

import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Consumer;

/** 后台对话运行的内存缓存：让 SSE 断开不取消真实执行，并支持短时间内重连。 */
final class DetachedChatRunRegistry {

    private static final Logger log = LoggerFactory.getLogger(DetachedChatRunRegistry.class);

    private final long retentionMs;
    private final Map<String, Run> runs = new ConcurrentHashMap<>();

    DetachedChatRunRegistry(long retentionMs) {
        this.retentionMs = Math.max(1_000L, retentionMs);
    }

    Flux<ChatStreamEvent> attach(String agentId, String runId, String requester) {
        if (agentId == null || agentId.isBlank() || runId == null || runId.isBlank()) return null;
        Run run = runs.get(runId.trim());
        if (run == null || !agentId.equals(run.agentId)) return null;
        if (requester != null && !requester.isBlank() && !requester.equals(run.userId)) return null;
        return run.frames;
    }

    Flux<ChatStreamEvent> register(
            String runId,
            String agentId,
            String userId,
            Flux<ChatStreamEvent> source,
            Consumer<ChatStreamEvent> observer) {
        Sinks.Many<ChatStreamEvent> sink = Sinks.many().replay().all();
        Run run = new Run(agentId, userId, sink.asFlux());
        Run previous = runs.put(runId, run);
        if (previous != null) {
            Disposable old = previous.subscription.get();
            if (old != null) old.dispose();
            log.warn("[Chat] 覆盖了重复 runId 的后台执行缓存 run={}", runId);
        }
        Disposable subscription = source.subscribe(
                frame -> {
                    if (observer != null) {
                        try {
                            observer.accept(frame);
                        } catch (RuntimeException error) {
                            log.warn("[Chat] 后台执行观察者处理帧失败 run={} type={} err={}",
                                    runId, frame.type(), error.toString());
                        }
                    }
                    Sinks.EmitResult emitted = sink.tryEmitNext(frame);
                    if (emitted != Sinks.EmitResult.OK) {
                        log.warn("[Chat] 后台执行帧入队失败 run={} type={} result={}",
                                runId, frame.type(), emitted);
                    }
                },
                error -> {
                    sink.tryEmitError(error);
                    scheduleEviction(runId, run);
                },
                () -> {
                    sink.tryEmitComplete();
                    scheduleEviction(runId, run);
                });
        run.subscription.set(subscription);
        return run.frames;
    }

    private void scheduleEviction(String runId, Run run) {
        Schedulers.parallel().schedule(
                () -> runs.remove(runId, run), retentionMs, TimeUnit.MILLISECONDS);
    }

    @PreDestroy
    void shutdown() {
        for (Run run : runs.values()) {
            Disposable subscription = run.subscription.get();
            if (subscription != null) subscription.dispose();
        }
        runs.clear();
    }

    private static final class Run {
        private final String agentId;
        private final String userId;
        private final Flux<ChatStreamEvent> frames;
        private final AtomicReference<Disposable> subscription = new AtomicReference<>();

        private Run(String agentId, String userId, Flux<ChatStreamEvent> frames) {
            this.agentId = agentId;
            this.userId = userId;
            this.frames = frames;
        }
    }
}

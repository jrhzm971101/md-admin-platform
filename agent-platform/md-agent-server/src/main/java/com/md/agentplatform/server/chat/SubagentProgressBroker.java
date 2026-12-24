package com.md.agentplatform.server.chat;

import org.springframework.stereotype.Component;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Sinks;

import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * 把子 Agent 的公开进度摘要实时桥接到父对话流。
 *
 * <p>父 Harness 在 {@code task_output} 上等待时不会产生新的模型输出，子 Agent 的内部事件
 * 又只进入执行链路，不会出现在父 SSE 中。本桥只传“谁、第几轮、在调用什么工具、状态”，
 * 不传 thinking、工具入参和工具返回正文。
 */
@Component
public class SubagentProgressBroker {

    public record ChildProgress(
            String runId,
            String agentId,
            int iteration,
            String phase,
            String tool,
            String summary,
            String state,
            long atMs) {
    }

    public record ToolAction(
            String runId,
            String callId,
            String name,
            String summary,
            String phase,
            String state,
            String kind,
            long atMs) {

        /** 兼容旧调用：没有生命周期字段时按开始动作处理。 */
        public ToolAction(
                String runId,
                String callId,
                String name,
                String summary,
                long atMs) {
            this(runId, callId, name, summary, "start", "RUNNING", "tool", atMs);
        }
    }

    private final Map<String, Sinks.Many<ChildProgress>> streams = new ConcurrentHashMap<>();
    private final Map<String, Sinks.Many<ToolAction>> toolStreams = new ConcurrentHashMap<>();

    public Flux<ChildProgress> stream(String runId) {
        if (runId == null || runId.isBlank()) {
            return Flux.empty();
        }
        return sink(runId).asFlux();
    }

    public void publish(ChildProgress progress) {
        if (progress == null || progress.runId() == null || progress.runId().isBlank()
                || progress.agentId() == null || progress.agentId().isBlank()) {
            return;
        }
        Sinks.Many<ChildProgress> sink = streams.get(progress.runId());
        if (sink != null) {
            sink.tryEmitNext(progress);
        }
    }

    public Flux<ToolAction> toolActions(String runId) {
        if (runId == null || runId.isBlank()) {
            return Flux.empty();
        }
        return toolSink(runId).asFlux();
    }

    public void publishToolAction(ToolAction action) {
        if (action == null || action.runId() == null || action.runId().isBlank()
                || action.callId() == null || action.callId().isBlank()
                || action.summary() == null || action.summary().isBlank()) {
            return;
        }
        Sinks.Many<ToolAction> sink = toolStreams.get(action.runId());
        if (sink != null) {
            sink.tryEmitNext(action);
        }
    }

    public void complete(String runId) {
        if (runId == null || runId.isBlank()) {
            return;
        }
        Sinks.Many<ChildProgress> sink = streams.remove(runId);
        if (sink != null) {
            sink.tryEmitComplete();
        }
        Sinks.Many<ToolAction> toolSink = toolStreams.remove(runId);
        if (toolSink != null) {
            toolSink.tryEmitComplete();
        }
    }

    private Sinks.Many<ChildProgress> sink(String runId) {
        return streams.computeIfAbsent(runId, ignored -> Sinks.many()
                .multicast()
                .onBackpressureBuffer(256, false));
    }

    private Sinks.Many<ToolAction> toolSink(String runId) {
        return toolStreams.computeIfAbsent(runId, ignored -> Sinks.many()
                .multicast()
                .onBackpressureBuffer(256, false));
    }
}

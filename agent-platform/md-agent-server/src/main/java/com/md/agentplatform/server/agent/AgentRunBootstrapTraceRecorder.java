package com.md.agentplatform.server.agent;

import com.md.agentplatform.model.trace.model.AgentTraceErrorCode;
import com.md.agentplatform.model.trace.model.AgentTraceRun;
import com.md.agentplatform.server.trace.AgentTraceRegistry;
import io.agentscope.core.agent.Agent;
import io.agentscope.core.agent.RuntimeContext;
import io.agentscope.core.event.AgentEvent;
import io.agentscope.core.message.Msg;
import io.agentscope.harness.agent.HarnessAgent;
import org.springframework.stereotype.Component;
import reactor.core.publisher.Flux;

import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * 为“还没进入业务中间件就失败”的调用补一条失败链路。
 *
 * <p>HARNESS 的沙箱创建发生在 {@link HarnessAgent#streamEvents(List, RuntimeContext)} 的
 * Flux 资源获取阶段，早于 ReAct 中间件链。沙箱失败时 {@code AgentLifecycleTraceMiddleware.onAgent}
 * 根本没有机会执行，于是聊天页已经拿到了 runId，执行链路列表却没有这条 run。
 *
 * <p>本类只在前置失败且 Registry 中确实没有该 runId 时补记，正常调用不会产生重复链路。
 */
@Component
public class AgentRunBootstrapTraceRecorder {

    private final AgentTraceRegistry traceRegistry;

    public AgentRunBootstrapTraceRecorder(AgentTraceRegistry traceRegistry) {
        this.traceRegistry = traceRegistry;
    }

    public Flux<AgentEvent> recordIfMissing(
            Agent agent,
            RuntimeContext ctx,
            List<Msg> messages,
            Flux<AgentEvent> execution) {
        String runId = AgentTraceRegistry.peekRunId(ctx);
        if (runId == null || runId.isBlank()) {
            return execution;
        }
        return execution.doOnError(failure -> {
            // 页面对话会在发出 run 帧前提前登记 trace；此时 live(runId) 已经存在（RUNNING），
            // bootstrap 失败时必须把它收口成 FAILED，而不是像旧实现那样直接 return 留下假运行中。
            AgentTraceRun live = traceRegistry.live(runId);
            AgentTraceRun run = live != null
                    ? live
                    : traceRegistry.start(
                            agent.getName(),
                            agent instanceof HarnessAgent
                                    ? AgentTraceRun.AGENT_KIND_HARNESS
                                    : AgentTraceRun.AGENT_KIND_REACT,
                            ctx.getSessionId(),
                            ctx.getUserId(),
                            Map.of(
                                    "messageCount", messages == null ? 0 : messages.size(),
                                    "bootstrapFailure", true),
                            runId,
                            AgentTraceRegistry.peekSource(ctx),
                            AgentTraceRegistry.peekWorkflowRunId(ctx),
                            AgentTraceRegistry.peekWorkflowNodeKey(ctx),
                            null,
                            null);
            if (!AgentTraceRun.STATUS_RUNNING.equals(run.getStatus())) {
                return;
            }
            String summary = failure.getClass().getSimpleName()
                    + (failure.getMessage() == null ? "" : ": " + failure.getMessage());
            traceRegistry.finish(
                    run,
                    AgentTraceRun.STATUS_FAILED,
                    0, 0, 0,
                    summary,
                    errorCodeOf(failure),
                    Map.of("bootstrapFailure", true));
        });
    }

    private static String errorCodeOf(Throwable failure) {
        Throwable current = failure;
        while (current != null) {
            String message = current.getMessage();
            if (message != null
                    && message.toLowerCase(Locale.ROOT).contains("sandbox")) {
                return AgentTraceErrorCode.SANDBOX_ERROR.name();
            }
            current = current.getCause();
        }
        return AgentTraceErrorCode.INTERNAL_ERROR.name();
    }
}

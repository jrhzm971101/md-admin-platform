package com.md.agentplatform.server.channel;

import com.md.agentplatform.server.runtime.AgentRunCoordinator;
import com.md.agentplatform.server.trace.AgentTraceRegistry;
import com.md.agentplatform.server.trace.TraceRunIdGenerator;
import io.agentscope.core.agent.RuntimeContext;
import io.agentscope.core.event.AgentEvent;
import io.agentscope.core.message.Msg;
import io.agentscope.harness.agent.HarnessAgent;
import io.agentscope.harness.agent.gateway.Gateway;
import io.agentscope.harness.agent.gateway.MsgContext;
import io.agentscope.harness.agent.gateway.channel.InboundMessage;
import io.agentscope.harness.agent.gateway.channel.OutboundAddress;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 官方 Gateway 的执行协调装饰器。
 *
 * <p>官方回调式通道会直接调用 {@link Gateway#run} / {@link Gateway#runStream}，
 * 不经过项目的 {@code AgentManager.stream}。如果只包裹后者，GitLab / DingTalk 等
 * 官方通道会绕过同会话租约。本类把同样的协调规则放到 Gateway 边界。
 *
 * <p>Gateway 的 {@link MsgContext#canonicalKey()} 被用作平台会话键；它正是官方网关
 * 生成和复用会话时的稳定输入。{@code MsgContext.extra["agentId"]} 决定租约里的 Agent，
 * 缺失时使用主 Agent，与官方 Gateway 自身的回落语义一致。
 */
final class CoordinatedGateway implements Gateway {

    private final Gateway delegate;
    private final AgentRunCoordinator coordinator;
    private final Map<String, HarnessAgent> agents;
    private final String mainAgentId;

    CoordinatedGateway(
            Gateway delegate,
            AgentRunCoordinator coordinator,
            Map<String, HarnessAgent> agents,
            String mainAgentId) {
        this.delegate = delegate;
        this.coordinator = coordinator;
        this.agents = new LinkedHashMap<>(agents);
        this.mainAgentId = mainAgentId;
    }

    @Override
    public void bindMainAgent(HarnessAgent mainAgent) {
        delegate.bindMainAgent(mainAgent);
    }

    @Override
    public void registerAgent(String agentId, HarnessAgent agent) {
        delegate.registerAgent(agentId, agent);
        agents.put(agentId, agent);
    }

    @Override
    public Mono<Msg> run(MsgContext context, List<Msg> messages) {
        return run(context, messages, null, null, null);
    }

    @Override
    public Mono<Msg> run(MsgContext context, List<Msg> messages, OutboundAddress address) {
        return run(context, messages, address, null, null);
    }

    @Override
    public Mono<Msg> run(
            MsgContext context,
            List<Msg> messages,
            OutboundAddress address,
            RuntimeContext runtimeContext) {
        return run(context, messages, address, runtimeContext, null);
    }

    @Override
    public Mono<Msg> run(
            MsgContext context,
            List<Msg> messages,
            OutboundAddress address,
            RuntimeContext runtimeContext,
            InboundMessage inboundMessage) {
        RunTarget target = target(context, runtimeContext);
        return coordinator.executeMono(
                target.agentId(),
                target.runtimeContext(),
                () -> delegate.run(context, messages, address, target.runtimeContext(), inboundMessage),
                () -> interrupt(target),
                () -> interrupt(target));
    }

    @Override
    public Flux<AgentEvent> runStream(MsgContext context, List<Msg> messages) {
        return runStream(context, messages, null, null, null);
    }

    @Override
    public Flux<AgentEvent> runStream(
            MsgContext context,
            List<Msg> messages,
            OutboundAddress address) {
        return runStream(context, messages, address, null, null);
    }

    @Override
    public Flux<AgentEvent> runStream(
            MsgContext context,
            List<Msg> messages,
            OutboundAddress address,
            RuntimeContext runtimeContext) {
        return runStream(context, messages, address, runtimeContext, null);
    }

    @Override
    public Flux<AgentEvent> runStream(
            MsgContext context,
            List<Msg> messages,
            OutboundAddress address,
            RuntimeContext runtimeContext,
            InboundMessage inboundMessage) {
        RunTarget target = target(context, runtimeContext);
        return coordinator.execute(
                target.agentId(),
                target.runtimeContext(),
                () -> delegate.runStream(context, messages, address, target.runtimeContext(), inboundMessage),
                () -> interrupt(target),
                () -> interrupt(target));
    }

    @Override
    public Mono<Msg> runSubagent(String subagentId, List<Msg> messages) {
        // 子 Agent 是父 run 内部的执行单元，父调用已经持有的平台会话租约覆盖整棵调用树。
        // 这里再按 subagentId 抢一把锁会制造第二个真相源。
        return delegate.runSubagent(subagentId, messages);
    }

    @Override
    public Flux<AgentEvent> runSubagentStream(String subagentId, List<Msg> messages) {
        return delegate.runSubagentStream(subagentId, messages);
    }

    private RunTarget target(MsgContext context, RuntimeContext provided) {
        MsgContext actual = context == null ? MsgContext.defaultContext() : context;
        String requestedAgent = actual.extra() == null ? null : actual.extra().get("agentId");
        String agentId = requestedAgent != null && !requestedAgent.isBlank()
                ? requestedAgent.trim()
                : mainAgentId;
        String sessionId = actual.canonicalKey();
        String userId = firstText(actual.userId(),
                provided == null ? null : provided.getUserId(),
                "gateway");
        return new RunTarget(agentId, runtime(provided, sessionId, userId));
    }

    private static RuntimeContext runtime(
            RuntimeContext provided,
            String sessionId,
            String userId) {
        RuntimeContext.Builder builder = provided == null
                ? RuntimeContext.builder()
                : RuntimeContext.builder(provided);
        String runId = provided == null ? null : AgentTraceRegistry.peekRunId(provided);
        if (runId == null || runId.isBlank()) {
            runId = TraceRunIdGenerator.next();
        }
        return builder
                .sessionId(sessionId)
                .userId(userId)
                .put(AgentTraceRegistry.RUN_ID_ATTR, runId)
                .put(AgentTraceRegistry.SOURCE_ATTR, "gateway")
                .build();
    }

    private void interrupt(RunTarget target) {
        HarnessAgent agent = agents.get(target.agentId());
        if (agent == null) {
            return;
        }
        agent.interrupt(
                target.runtimeContext().getUserId(),
                target.runtimeContext().getSessionId());
    }

    private static String firstText(String first, String second, String fallback) {
        if (first != null && !first.isBlank()) {
            return first.trim();
        }
        if (second != null && !second.isBlank()) {
            return second.trim();
        }
        return fallback;
    }

    private record RunTarget(String agentId, RuntimeContext runtimeContext) {
    }
}

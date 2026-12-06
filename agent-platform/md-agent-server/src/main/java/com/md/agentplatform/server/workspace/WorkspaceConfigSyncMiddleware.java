package com.md.agentplatform.server.workspace;

import io.agentscope.core.agent.Agent;
import io.agentscope.core.agent.RuntimeContext;
import io.agentscope.core.event.AgentEvent;
import io.agentscope.core.middleware.AgentInput;
import io.agentscope.core.middleware.MiddlewareBase;
import io.agentscope.harness.agent.sandbox.SandboxAcquireResult;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;
import reactor.core.scheduler.Schedulers;

import java.util.Set;
import java.util.function.Function;

/** 每次 Agent 调用前检查工作区配置 revision，并把变更投影进当前 Sandbox。 */
public final class WorkspaceConfigSyncMiddleware implements MiddlewareBase {

    private static final String CONTEXT_SYNCED = WorkspaceConfigSyncMiddleware.class.getName() + ".synced";

    private final WorkspaceConfigService service;
    private final String agentName;

    public WorkspaceConfigSyncMiddleware(WorkspaceConfigService service, String agentName) {
        this.service = service;
        this.agentName = agentName;
    }

    @Override
    public Set<ExtensionPoint> activePoints() {
        return Set.of(ExtensionPoint.ON_AGENT);
    }

    @Override
    public Flux<AgentEvent> onAgent(
            Agent agent,
            RuntimeContext ctx,
            AgentInput input,
            Function<AgentInput, Flux<AgentEvent>> next) {
        if (ctx == null || !agentName.equals(agent.getName())
                || Boolean.TRUE.equals(ctx.get(CONTEXT_SYNCED))) {
            return next.apply(input);
        }
        SandboxAcquireResult acquired = ctx.get(SandboxAcquireResult.class);
        if (acquired == null || acquired.getSandbox() == null || acquired.isReleased()) {
            return next.apply(input);
        }
        String userId = ctx.getUserId();
        return Mono.fromRunnable(() -> {
                    service.syncToSandbox(agentName, userId, acquired.getSandbox());
                    ctx.put(CONTEXT_SYNCED, true);
                })
                .subscribeOn(Schedulers.boundedElastic())
                .thenMany(Flux.defer(() -> next.apply(input)));
    }
}

package com.md.agentplatform.server.workspace;

import com.md.agentplatform.server.chat.ChatAttachmentSandboxService;
import io.agentscope.core.agent.Agent;
import io.agentscope.core.agent.RuntimeContext;
import io.agentscope.core.event.AgentEvent;
import io.agentscope.core.middleware.AgentInput;
import io.agentscope.core.middleware.MiddlewareBase;
import io.agentscope.harness.agent.sandbox.SandboxAcquireResult;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;
import reactor.core.scheduler.Schedulers;

import java.util.Set;
import java.util.function.Function;

/**
 * Agent 调用前后同步工作区配置：
 * <ul>
 *   <li>调用前：把 TOS 当前 revision 的工作区配置投影进 Sandbox；</li>
 *   <li>调用后：把 Agent 在沙箱中修改的受管工作区文件写回当前 Agent 的 TOS 工作区配置仓库，
 *       供后续会话复用并在页面查看。</li>
 * </ul>
 */
public final class WorkspaceConfigSyncMiddleware implements MiddlewareBase {

    private static final Logger log = LoggerFactory.getLogger(WorkspaceConfigSyncMiddleware.class);

    private static final String CONTEXT_SYNCED = WorkspaceConfigSyncMiddleware.class.getName() + ".synced";
    private static final String CONTEXT_FLUSHED = WorkspaceConfigSyncMiddleware.class.getName() + ".flushed";

    private final WorkspaceConfigService service;
    private final String agentName;
    private final ChatAttachmentSandboxService attachmentService;

    public WorkspaceConfigSyncMiddleware(WorkspaceConfigService service, String agentName) {
        this(service, agentName, null);
    }

    public WorkspaceConfigSyncMiddleware(
            WorkspaceConfigService service,
            String agentName,
            ChatAttachmentSandboxService attachmentService) {
        this.service = service;
        this.agentName = agentName;
        this.attachmentService = attachmentService;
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
        if (ctx == null || !agentName.equals(agent.getName())) {
            return next.apply(input);
        }
        SandboxAcquireResult acquired = ctx.get(SandboxAcquireResult.class);
        if (acquired == null || acquired.getSandbox() == null || acquired.isReleased()) {
            return next.apply(input);
        }
        String userId = ctx.getUserId();
        Mono<Void> preSync = Boolean.TRUE.equals(ctx.get(CONTEXT_SYNCED))
                ? Mono.<Void>empty()
                : Mono.fromRunnable(() -> {
                            service.syncToSandbox(agentName, userId, acquired.getSandbox());
                            ctx.put(CONTEXT_SYNCED, true);
                        })
                        .subscribeOn(Schedulers.boundedElastic())
                        .then();
        Mono<AgentInput> preparedInput = preSync.then(Mono.fromCallable(() ->
                        attachmentService == null
                                ? input
                                : attachmentService.materialize(
                                        acquired.getSandbox(), ctx, input))
                .subscribeOn(Schedulers.boundedElastic()));
        return preparedInput.flatMapMany(effectiveInput -> {
            Flux<AgentEvent> stream = next.apply(effectiveInput);
            return stream
                    .concatWith(Flux.defer(() ->
                            flushWorkspace(ctx, acquired.getSandbox()).thenMany(Flux.empty())))
                    .onErrorResume(error -> Flux.defer(() ->
                            flushWorkspace(ctx, acquired.getSandbox()).thenMany(Flux.error(error))));
        });
    }

    private Mono<Void> flushWorkspace(RuntimeContext ctx, io.agentscope.harness.agent.sandbox.Sandbox sandbox) {
        if (Boolean.TRUE.equals(ctx.get(CONTEXT_FLUSHED))) {
            return Mono.empty();
        }
        ctx.put(CONTEXT_FLUSHED, true);
        return Mono.fromRunnable(() -> {
            try {
                int changed = service.syncFromSandbox(agentName, sandbox);
                if (changed > 0) {
                    log.info("[Workspace] 本轮工作区变更已同步到 TOS agent={} changed={}", agentName, changed);
                }
            } catch (Exception error) {
                // 工作区回写是旁路能力，同步失败不能覆盖本轮对话结果。
                log.warn("[Workspace] 本轮工作区同步失败 agent={} err={}", agentName, error.toString());
            }
        }).subscribeOn(Schedulers.boundedElastic()).then();
    }
}

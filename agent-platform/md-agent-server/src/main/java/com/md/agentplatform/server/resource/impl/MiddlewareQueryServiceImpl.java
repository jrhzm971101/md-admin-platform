package com.md.agentplatform.server.resource.impl;

import com.md.agentplatform.server.controlplane.MiddlewareCatalog;
import com.md.agentplatform.model.resource.response.MiddlewareChainView;
import com.md.agentplatform.server.resource.MiddlewareQueryService;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.stereotype.Service;
import reactor.core.publisher.Mono;

import java.util.List;

/** 中间件只读查询实现。 */
@Service
public class MiddlewareQueryServiceImpl implements MiddlewareQueryService {

    private final MiddlewareCatalog middlewareCatalog;

    public MiddlewareQueryServiceImpl(MiddlewareCatalog middlewareCatalog) {
        this.middlewareCatalog = middlewareCatalog;
    }

    @Override
    public Mono<List<MiddlewareCatalog.MiddlewareMeta>> catalog(Jwt jwt) {
        return ResourceExecution.blocking(middlewareCatalog::list);
    }

    @Override
    public Mono<MiddlewareChainView> chain() {
        return Mono.just(new MiddlewareChainView(
                List.of("AgentLifecycleTraceMiddleware", "AgentReasoningTraceMiddleware",
                        "AgentActingTraceMiddleware", "AgentControlEventTraceMiddleware"),
                "其余中间件按 agent 的 md_agent_ref.middleware 声明挂载，见 agent 详情"));
    }
}

package com.md.agentplatform.server.resource;

import com.md.agentplatform.model.resource.response.MiddlewareChainView;

import com.md.agentplatform.server.controlplane.MiddlewareCatalog;
import org.springframework.security.oauth2.jwt.Jwt;
import reactor.core.publisher.Mono;

import java.util.List;

/** 中间件只读目录查询。 */
public interface MiddlewareQueryService {

    Mono<List<MiddlewareCatalog.MiddlewareMeta>> catalog(Jwt jwt);

    Mono<MiddlewareChainView> chain();
}

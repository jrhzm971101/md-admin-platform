package com.md.agentplatform.controller.controlplane;

import com.md.agentplatform.server.controlplane.MiddlewareCatalog;
import com.md.agentplatform.model.resource.response.MiddlewareChainView;
import com.md.agentplatform.server.resource.MiddlewareQueryService;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import reactor.core.publisher.Mono;

import java.util.List;

/** 中间件只读目录的 HTTP 协议适配层。 */
@RestController
@RequestMapping("/api/resources/middleware")
public class MiddlewareController {

    private final MiddlewareQueryService service;

    public MiddlewareController(MiddlewareQueryService service) {
        this.service = service;
    }

    @GetMapping("/catalog")
    public Mono<List<MiddlewareCatalog.MiddlewareMeta>> catalog(@AuthenticationPrincipal Jwt jwt) {
        return service.catalog(jwt);
    }

    @GetMapping
    public Mono<MiddlewareChainView> chain() {
        return service.chain();
    }
}

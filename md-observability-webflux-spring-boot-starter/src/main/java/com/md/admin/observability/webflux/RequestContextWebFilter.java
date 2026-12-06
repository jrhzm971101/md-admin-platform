package com.md.admin.observability.webflux;

import com.md.admin.common.core.web.RequestIdentity;
import org.springframework.core.Ordered;
import org.springframework.http.server.reactive.ServerHttpRequest;
import org.springframework.web.server.ServerWebExchange;
import org.springframework.web.server.WebFilter;
import org.springframework.web.server.WebFilterChain;
import org.slf4j.MDC;
import reactor.core.publisher.Mono;

/**
 * 为每个入口请求生成或校验 {@code X-Request-ID}，并写入 Reactor Context 与响应头。
 *
 * <p>网关先执行一次后，下游服务会读取同一个请求头，不会各自生成不同 id。
 */
public class RequestContextWebFilter implements WebFilter, Ordered {

    @Override
    public Mono<Void> filter(ServerWebExchange exchange, WebFilterChain chain) {
        String incoming = exchange.getRequest().getHeaders().getFirst(RequestIdentity.HEADER);
        String requestId = RequestIdentity.resolve(incoming);

        ServerHttpRequest request = exchange.getRequest().mutate()
                .headers(headers -> headers.set(RequestIdentity.HEADER, requestId))
                .build();
        ServerWebExchange mutated = exchange.mutate().request(request).build();
        mutated.getAttributes().put(RequestIdentity.CONTEXT_KEY, requestId);
        mutated.getResponse().beforeCommit(() -> {
            mutated.getResponse().getHeaders().set(RequestIdentity.HEADER, requestId);
            return Mono.empty();
        });

        return Mono.deferContextual(context -> {
                    MDC.put(RequestIdentity.MDC_KEY,
                            context.getOrDefault(RequestIdentity.CONTEXT_KEY, requestId));
                    return chain.filter(mutated)
                            .doFinally(signal -> MDC.remove(RequestIdentity.MDC_KEY));
                })
                .contextWrite(context -> context.put(RequestIdentity.CONTEXT_KEY, requestId));
    }

    @Override
    public int getOrder() {
        return Ordered.HIGHEST_PRECEDENCE;
    }
}

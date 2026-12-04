package com.md.agentplatform.config;

import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.http.HttpStatus;
import org.springframework.security.core.Authentication;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.core.context.ReactiveSecurityContextHolder;
import org.springframework.stereotype.Component;
import org.springframework.web.server.ServerWebExchange;
import org.springframework.web.server.WebFilter;
import org.springframework.web.server.WebFilterChain;
import org.springframework.web.server.ResponseStatusException;
import reactor.core.publisher.Mono;

/**
 * 已认证主体覆盖客户端可伪造的 X-Operator。
 *
 * <p>控制面用 X-Operator 记录 created_by。接入 JWT 后 created_by 来自
 * token 的 {@code preferred_username}，不使用数字 subject；用户名由 IAM 保证唯一。
 * 这里必须覆盖客户端传入的同名请求头，否则“只看自己创建的资源”可被伪造。
 */
@Component
@Order(Ordered.LOWEST_PRECEDENCE)
public class ActorHeaderWebFilter implements WebFilter {

    @Override
    public Mono<Void> filter(ServerWebExchange exchange, WebFilterChain chain) {
        return ReactiveSecurityContextHolder.getContext()
                .map(context -> context.getAuthentication())
                .filter(Authentication::isAuthenticated)
                .flatMap(authentication -> {
                    Object principal = authentication.getPrincipal();
                    if (!(principal instanceof Jwt jwt)) {
                        return chain.filter(exchange);
                    }
                    String username = jwt.getClaimAsString("preferred_username");
                    if (username == null || username.isBlank()) {
                        return Mono.error(new ResponseStatusException(
                                HttpStatus.UNAUTHORIZED,
                                "JWT 缺少 preferred_username"));
                    }
                    ServerWebExchange authenticated = exchange.mutate().request(
                            exchange.getRequest().mutate()
                                    .headers(headers -> headers.set("X-Operator", username.trim()))
                                    .build()).build();
                    return chain.filter(authenticated);
                })
                .switchIfEmpty(Mono.defer(() -> chain.filter(exchange)));
    }
}

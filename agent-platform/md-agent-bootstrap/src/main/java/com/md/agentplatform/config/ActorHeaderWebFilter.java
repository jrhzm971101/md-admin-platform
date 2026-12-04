package com.md.agentplatform.config;

import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.security.core.Authentication;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.core.context.ReactiveSecurityContextHolder;
import org.springframework.stereotype.Component;
import org.springframework.web.server.ServerWebExchange;
import org.springframework.web.server.WebFilter;
import org.springframework.web.server.WebFilterChain;
import reactor.core.publisher.Mono;

/**
 * 已认证主体覆盖客户端可伪造的 X-Operator。
 *
 * <p>控制面 historically 用 X-Operator 记录 created_by；接入 JWT 后 created_by 必须来自
 * token subject，否则“只看自己创建的资源”会被一个可随意填写的请求头绕过。
 */
@Component
@Order(Ordered.LOWEST_PRECEDENCE)
public class ActorHeaderWebFilter implements WebFilter {

    @Override
    public Mono<Void> filter(ServerWebExchange exchange, WebFilterChain chain) {
        return ReactiveSecurityContextHolder.getContext()
                .map(context -> context.getAuthentication())
                .filter(Authentication::isAuthenticated)
                .map(Authentication::getPrincipal)
                .filter(Jwt.class::isInstance)
                .cast(Jwt.class)
                .map(Jwt::getSubject)
                .filter(subject -> subject != null && !subject.isBlank())
                .map(subject -> exchange.mutate().request(
                        exchange.getRequest().mutate()
                                .headers(headers -> headers.set("X-Operator", subject))
                                .build()).build())
                .defaultIfEmpty(exchange)
                .flatMap(chain::filter);
    }
}

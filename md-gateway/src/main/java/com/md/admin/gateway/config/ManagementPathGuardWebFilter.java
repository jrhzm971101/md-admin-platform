package com.md.admin.gateway.config;

import org.springframework.core.Ordered;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Component;
import org.springframework.web.server.ServerWebExchange;
import org.springframework.web.server.WebFilter;
import org.springframework.web.server.WebFilterChain;
import reactor.core.publisher.Mono;

import java.util.regex.Pattern;

/**
 * 只允许健康检查暴露到公共入口；业务服务的 Prometheus/Actuator 其它端点仅供集群内抓取。
 */
@Component
public class ManagementPathGuardWebFilter implements WebFilter, Ordered {

    private static final Pattern INTERNAL_PLATFORM_MANAGEMENT = Pattern.compile(
            "^/(?:agent-platform|data-platform|personnel-platform)/actuator/"
                    + "(?!health(?:/|$)).*$");

    @Override
    public Mono<Void> filter(ServerWebExchange exchange, WebFilterChain chain) {
        String path = exchange.getRequest().getPath().pathWithinApplication().value();
        if (INTERNAL_PLATFORM_MANAGEMENT.matcher(path).matches()) {
            exchange.getResponse().setStatusCode(HttpStatus.NOT_FOUND);
            return exchange.getResponse().setComplete();
        }
        return chain.filter(exchange);
    }

    @Override
    public int getOrder() {
        return Ordered.HIGHEST_PRECEDENCE + 10;
    }
}

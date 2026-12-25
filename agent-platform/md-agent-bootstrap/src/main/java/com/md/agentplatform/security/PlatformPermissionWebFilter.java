package com.md.agentplatform.security;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.md.agentplatform.server.dataaccess.DataRoleAccessService;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.core.io.buffer.DataBuffer;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.ReactiveSecurityContextHolder;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.stereotype.Component;
import org.springframework.web.server.ServerWebExchange;
import org.springframework.web.server.WebFilter;
import org.springframework.web.server.WebFilterChain;
import reactor.core.publisher.Mono;

import java.nio.charset.StandardCharsets;
import java.util.Map;

/**
 * Agent API 的平台操作权限闸门。
 *
 * <p>该方法只判断“能不能做这类操作”；资源列表和详情对平台用户共享，具体资源能否使用或
 * 修改由 {@link DataRoleAccessService} 在运行期校验。两层必须同时满足。
 */
@Component
@Order(Ordered.LOWEST_PRECEDENCE - 1)
public class PlatformPermissionWebFilter implements WebFilter {

    private final DataRoleAccessService authorization;
    private final ObjectMapper objectMapper;

    public PlatformPermissionWebFilter(
            DataRoleAccessService authorization,
            ObjectMapper objectMapper) {
        this.authorization = authorization;
        this.objectMapper = objectMapper;
    }

    @Override
    public Mono<Void> filter(ServerWebExchange exchange, WebFilterChain chain) {
        String path = exchange.getRequest().getPath().pathWithinApplication().value();
        if (!authorization.isSecurityEnabled() || !path.startsWith("/api/")) {
            return chain.filter(exchange);
        }
        Mono<Jwt> authenticatedJwt = ReactiveSecurityContextHolder.getContext()
                .map(context -> context.getAuthentication())
                .map(Authentication::getPrincipal)
                .filter(Jwt.class::isInstance)
                .cast(Jwt.class);
        return authenticatedJwt
                .switchIfEmpty(Mono.defer(() -> unauthorized(exchange)
                        .then(Mono.<Jwt>empty())))
                .flatMap(jwt -> {
                    String required = requiredPermission(path, exchange.getRequest().getMethod());
                    if (required == null || authorization.hasPermission(jwt, required)) {
                        return chain.filter(exchange);
                    }
                    return forbidden(exchange, required);
                });
    }

    private static String requiredPermission(String path, HttpMethod method) {
        if (path.startsWith("/api/chat-confirmations")) {
            return "agent:use";
        }
        if (path.startsWith("/api/tool-approvals")) {
            return "approval:review";
        }
        if (path.startsWith("/api/data-roles")) {
            return "access:resource_grant:manage";
        }
        if (path.startsWith("/api/permission-rules") && method != HttpMethod.GET) {
            return "permission_rule:manage";
        }
        if (path.startsWith("/api/agents/") && path.endsWith("/chat")) {
            return "agent:use";
        }
        if (path.matches("^/api/agents/[^/]+/confirm$")) {
            return "agent:use";
        }
        // RAG 普通用户可检索、上传和删除自己的文档；Wiki 同步属于知识库维护操作。
        if (path.startsWith("/api/rag/wiki/sync")) {
            return "agent:manage";
        }
        if (path.startsWith("/api/rag/")) {
            return "agent:use";
        }
        return method == HttpMethod.GET ? "agent:use" : "agent:manage";
    }

    private Mono<Void> forbidden(ServerWebExchange exchange, String permission) {
        byte[] bytes;
        try {
            bytes = objectMapper.writeValueAsBytes(Map.of(
                    "error", "无权限执行该操作（缺少权限：" + permission + "）",
                    "code", "PLATFORM_PERMISSION_DENIED",
                    "detail", Map.of("permission", permission)));
        } catch (Exception e) {
            bytes = "{\"error\":\"forbidden\"}".getBytes(StandardCharsets.UTF_8);
        }
        exchange.getResponse().setStatusCode(HttpStatus.FORBIDDEN);
        exchange.getResponse().getHeaders().setContentType(MediaType.APPLICATION_JSON);
        DataBuffer buffer = exchange.getResponse().bufferFactory().wrap(bytes);
        return exchange.getResponse().writeWith(Mono.just(buffer));
    }

    private Mono<Void> unauthorized(ServerWebExchange exchange) {
        byte[] bytes;
        try {
            bytes = objectMapper.writeValueAsBytes(Map.of(
                    "error", "未登录或登录已过期，请重新登录",
                    "code", "AUTHENTICATION_REQUIRED"));
        } catch (Exception e) {
            bytes = "{\"error\":\"未登录或登录已过期，请重新登录\",\"code\":\"AUTHENTICATION_REQUIRED\"}"
                    .getBytes(StandardCharsets.UTF_8);
        }
        exchange.getResponse().setStatusCode(HttpStatus.UNAUTHORIZED);
        exchange.getResponse().getHeaders().setContentType(MediaType.APPLICATION_JSON);
        DataBuffer buffer = exchange.getResponse().bufferFactory().wrap(bytes);
        return exchange.getResponse().writeWith(Mono.just(buffer));
    }
}

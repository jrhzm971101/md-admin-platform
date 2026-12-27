package com.md.agentplatform.config;

import com.md.agentplatform.server.analytics.AnalyticsTelemetryService;
import com.md.agentplatform.server.analytics.entity.AuditLogEntity;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatusCode;
import org.springframework.security.core.context.ReactiveSecurityContextHolder;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.stereotype.Component;
import org.springframework.web.server.ServerWebExchange;
import org.springframework.web.server.WebFilter;
import org.springframework.web.server.WebFilterChain;
import reactor.core.publisher.Mono;

import java.net.InetSocketAddress;
import java.util.Locale;
import java.util.concurrent.atomic.AtomicReference;

/**
 * 控制面操作审计。
 *
 * <p>只记录有状态变化的方法；模型/工具调用由运行事实表记录，聊天请求不在这里重复。
 * 请求正文不落审计表，避免把消息、凭据或大对象复制到第二个存储面。
 */
@Component
@Order(Ordered.LOWEST_PRECEDENCE - 2)
public class AuditWebFilter implements WebFilter {

    private final AnalyticsTelemetryService telemetry;

    public AuditWebFilter(AnalyticsTelemetryService telemetry) {
        this.telemetry = telemetry;
    }

    @Override
    public Mono<Void> filter(ServerWebExchange exchange, WebFilterChain chain) {
        HttpMethod method = exchange.getRequest().getMethod();
        String path = logicalPath(exchange.getRequest().getPath().value());
        if (!shouldAudit(method, path)) {
            return chain.filter(exchange);
        }
        long startedAt = System.currentTimeMillis();
        AtomicReference<Throwable> failure = new AtomicReference<>();
        return actor(exchange)
                .flatMap(actor -> chain.filter(exchange)
                        .doOnError(failure::set)
                        .doFinally(signal -> record(exchange, actor, startedAt, failure.get())));
    }

    private Mono<String> actor(ServerWebExchange exchange) {
        String header = exchange.getRequest().getHeaders().getFirst("X-Operator");
        if (header != null && !header.isBlank()) {
            return Mono.just(header.trim());
        }
        return ReactiveSecurityContextHolder.getContext()
                .map(context -> context.getAuthentication() == null
                        ? "" : context.getAuthentication().getPrincipal())
                .filter(Jwt.class::isInstance)
                .cast(Jwt.class)
                .map(jwt -> jwt.getClaimAsString("preferred_username"))
                .defaultIfEmpty("");
    }

    private void record(
            ServerWebExchange exchange, String actor, long startedAt, Throwable failure) {
        String path = logicalPath(exchange.getRequest().getPath().value());
        HttpStatusCode statusCode = exchange.getResponse().getStatusCode();
        int status = statusCode == null
                ? (failure == null ? 0 : 500) : statusCode.value();
        AuditLogEntity event = new AuditLogEntity();
        event.setRequestId(exchange.getRequest().getHeaders().getFirst("X-Request-ID"));
        event.setTraceId(exchange.getRequest().getHeaders().getFirst("X-Trace-ID"));
        event.setActor(actor == null || actor.isBlank() ? "unknown" : actor);
        event.setResourceType(resourceType(path));
        event.setResourceKey(resourceKey(path, exchange));
        event.setAction(action(exchange.getRequest().getMethod(), path));
        event.setHttpMethod(exchange.getRequest().getMethod().name());
        event.setPath(path);
        event.setStatus(status > 0 && status < 400 ? "SUCCESS" : "FAILED");
        event.setHttpStatus(status == 0 ? null : status);
        event.setDurationMs(Math.max(0L, System.currentTimeMillis() - startedAt));
        InetSocketAddress remote = exchange.getRequest().getRemoteAddress();
        event.setClientIp(remote == null || remote.getAddress() == null
                ? null : remote.getAddress().getHostAddress());
        event.setDetail(failure == null ? null : failure.getClass().getSimpleName()
                + ": " + abbreviate(failure.getMessage(), 400));
        event.setOccurredAtMs(System.currentTimeMillis());
        telemetry.recordAudit(event);
    }

    private static boolean shouldAudit(HttpMethod method, String path) {
        if (method == null || !path.startsWith("/api/")) {
            return false;
        }
        if (method == HttpMethod.GET) {
            return path.equals("/api/workspace/config/file")
                    || path.equals("/api/workspace/file")
                    || path.equals("/api/state/sessions/raw")
                    || path.equals("/api/analytics/audit");
        }
        if (method == HttpMethod.HEAD || method == HttpMethod.OPTIONS) {
            return false;
        }
        return !path.matches("^/api/agents/[^/]+/(chat|confirm)$");
    }

    /**
     * WebFlux base-path 不会从 request.path 里消失。当前服务挂在 /agent-platform，
     * 审计语义必须按应用内 /api/... 路径判断；否则所有控制面操作都会被静默漏记。
     */
    private static String logicalPath(String raw) {
        if (raw == null || raw.isBlank()) {
            return "/";
        }
        if (raw.startsWith("/agent-platform/")) {
            return raw.substring("/agent-platform".length());
        }
        return raw.equals("/agent-platform") ? "/" : raw;
    }

    private static String resourceType(String path) {
        String[] parts = path.split("/");
        String root = parts.length > 2 ? parts[2] : "api";
        return switch (root) {
            case "agents" -> "AGENT";
            case "models" -> "MODEL";
            case "prompts" -> "PROMPT";
            case "skills" -> "SKILL";
            case "mcp" -> "MCP";
            case "resources" -> switch (parts.length > 3 ? parts[3] : "") {
                case "prompts" -> "PROMPT";
                case "skills" -> "SKILL";
                case "mcp" -> "MCP";
                default -> "RESOURCE";
            };
            case "tool-approvals" -> "TOOL_APPROVAL";
            case "permission-rules" -> "PERMISSION_RULE";
            case "data-roles" -> "DATA_ROLE";
            case "sessions" -> "SESSION";
            case "state" -> "STATE_STORE";
            case "workflows" -> "WORKFLOW";
            case "schedules" -> "SCHEDULE";
            case "channels" -> "CHANNEL";
            case "workspace" -> "WORKSPACE";
            case "environments" -> "ENVIRONMENT";
            case "evaluations" -> "EVALUATION";
            case "analytics" -> path.contains("/quotas") ? "MODEL_QUOTA" : "ANALYTICS";
            default -> root.toUpperCase(Locale.ROOT);
        };
    }

    private static String resourceKey(String path, ServerWebExchange exchange) {
        String[] parts = path.split("/");
        if (path.equals("/api/sessions") || path.startsWith("/api/sessions/")) {
            String sessionId = exchange.getRequest().getQueryParams().getFirst("sessionId");
            if (sessionId != null && !sessionId.isBlank()) {
                return sessionId.trim();
            }
        }
        if (path.startsWith("/api/analytics/quotas/") && parts.length > 4) {
            return parts[4];
        }
        if (path.startsWith("/api/evaluations/") && parts.length > 4) {
            return parts[4];
        }
        if (path.startsWith("/api/resources/") && parts.length > 4) {
            return parts[4];
        }
        return parts.length > 3 ? parts[3] : null;
    }

    private static String action(HttpMethod method, String path) {
        String lower = path.toLowerCase(Locale.ROOT);
        if (lower.endsWith("/publish")) return "PUBLISH";
        if (lower.endsWith("/rollback")) return "ROLLBACK";
        if (lower.endsWith("/reload")) return "RELOAD";
        if (lower.endsWith("/cancel")) return "CANCEL";
        if (lower.endsWith("/decision")) return "DECIDE";
        if (lower.endsWith("/titles/regenerate")) return "REGENERATE";
        if (lower.endsWith("/archive")) return "ARCHIVE";
        if (lower.endsWith("/unarchive")) return "UNARCHIVE";
        if (lower.contains("/quotas/")) return "UPDATE_QUOTA";
        if (HttpMethod.POST.equals(method)) return "CREATE";
        if (HttpMethod.PUT.equals(method) || HttpMethod.PATCH.equals(method)) return "UPDATE";
        if (HttpMethod.DELETE.equals(method)) return "DELETE";
        if (HttpMethod.GET.equals(method)) return "READ";
        return method.name();
    }

    private static String abbreviate(String value, int max) {
        if (value == null) {
            return null;
        }
        return value.length() <= max ? value : value.substring(0, max);
    }
}

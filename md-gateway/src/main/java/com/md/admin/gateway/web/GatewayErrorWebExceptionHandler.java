package com.md.admin.gateway.web;

import com.fasterxml.jackson.databind.ObjectMapper;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.web.reactive.error.ErrorWebExceptionHandler;
import org.springframework.cloud.gateway.support.NotFoundException;
import org.springframework.core.annotation.Order;
import org.springframework.core.io.buffer.DataBuffer;
import org.springframework.http.HttpStatus;
import org.springframework.http.HttpStatusCode;
import org.springframework.http.MediaType;
import org.springframework.stereotype.Component;
import org.springframework.web.server.ResponseStatusException;
import org.springframework.web.server.ServerWebExchange;
import reactor.core.publisher.Mono;

import java.net.ConnectException;
import java.net.UnknownHostException;
import java.nio.charset.StandardCharsets;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.concurrent.TimeoutException;

/**
 * 网关统一错误出口。
 *
 * <p>安全过滤器失败由各自的 entry point / access denied handler 输出；这里负责路由不存在、
 * 上游不可达、超时和其他未处理异常，保证响应始终是可解析 JSON。
 */
@Component
@Order(-2)
public class GatewayErrorWebExceptionHandler implements ErrorWebExceptionHandler {

    private static final Logger log = LoggerFactory.getLogger(GatewayErrorWebExceptionHandler.class);

    private final ObjectMapper objectMapper;

    public GatewayErrorWebExceptionHandler(ObjectMapper objectMapper) {
        this.objectMapper = objectMapper;
    }

    @Override
    public Mono<Void> handle(ServerWebExchange exchange, Throwable error) {
        if (exchange.getResponse().isCommitted()) {
            return Mono.error(error);
        }
        ErrorSpec spec = classify(error);
        if (spec.status().is5xxServerError()) {
            log.error("[Gateway] {} path={}", error.getMessage(),
                    exchange.getRequest().getPath().value(), error);
        } else {
            log.warn("[Gateway] {} path={}", error.getMessage(),
                    exchange.getRequest().getPath().value());
        }
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("error", spec.message());
        body.put("code", spec.code());
        body.put("path", exchange.getRequest().getPath().value());
        byte[] bytes;
        try {
            bytes = objectMapper.writeValueAsBytes(body);
        } catch (Exception ignored) {
            bytes = "{\"error\":\"网关处理失败\",\"code\":\"GATEWAY_ERROR\"}"
                    .getBytes(StandardCharsets.UTF_8);
        }
        exchange.getResponse().setStatusCode(spec.status());
        exchange.getResponse().getHeaders().setContentType(MediaType.APPLICATION_JSON);
        DataBuffer buffer = exchange.getResponse().bufferFactory().wrap(bytes);
        return exchange.getResponse().writeWith(Mono.just(buffer));
    }

    private static ErrorSpec classify(Throwable error) {
        Throwable current = error;
        while (current != null) {
            if (current instanceof NotFoundException) {
                return new ErrorSpec(HttpStatus.NOT_FOUND, "NOT_FOUND",
                        "接口不存在或上游服务未注册");
            }
            if (current instanceof ResponseStatusException rse) {
                HttpStatusCode status = rse.getStatusCode();
                String reason = rse.getReason();
                if (reason == null || reason.isBlank()) {
                    reason = status.value() == 404 ? "请求的接口不存在" : "请求处理失败";
                }
                return new ErrorSpec(status, status.value() == 404 ? "NOT_FOUND" : "REQUEST_FAILED",
                        reason);
            }
            if (current instanceof ConnectException
                    || current instanceof UnknownHostException
                    || current instanceof TimeoutException) {
                return new ErrorSpec(HttpStatus.SERVICE_UNAVAILABLE, "UPSTREAM_UNAVAILABLE",
                        "上游服务暂时不可用，请稍后重试");
            }
            current = current.getCause();
        }
        return new ErrorSpec(HttpStatus.INTERNAL_SERVER_ERROR, "GATEWAY_ERROR",
                "网关处理失败：" + safeMessage(error));
    }

    private static String safeMessage(Throwable error) {
        Throwable current = error;
        String message = null;
        while (current != null) {
            if (current.getMessage() != null && !current.getMessage().isBlank()) {
                message = current.getMessage();
            }
            current = current.getCause();
        }
        if (message == null || message.isBlank()) {
            return "请稍后重试";
        }
        String singleLine = message.replaceAll("[\\r\\n]+", " ").trim();
        return singleLine.length() <= 180 ? singleLine : singleLine.substring(0, 180) + "...";
    }

    private record ErrorSpec(HttpStatusCode status, String code, String message) {
    }
}

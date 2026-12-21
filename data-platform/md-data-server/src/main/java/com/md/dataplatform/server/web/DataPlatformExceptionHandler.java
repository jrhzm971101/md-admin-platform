package com.md.dataplatform.server.web;

import com.md.admin.common.core.exception.BizException;
import com.md.dataplatform.model.rsp.ApiErrorRsp;
import com.md.dataplatform.server.client.MagicPayloadException;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;
import org.springframework.web.reactive.resource.NoResourceFoundException;
import org.springframework.web.server.MethodNotAllowedException;
import org.springframework.web.server.ResponseStatusException;
import org.springframework.web.server.ServerWebExchange;
import org.springframework.web.server.ServerWebInputException;
import reactor.core.publisher.Mono;

import java.util.UUID;

/**
 * data-platform 全局异常处理。
 *
 * <p>这里刻意使用真实 HTTP 状态码，并把原因放在 message 字段（readApiError 认这个字段），
 * 避免 200 的失败响应被前端当成成功。
 *
 * <p>成功响应不受影响：R 包装的接口（/data/ping、/data/metric-sync）与裸 JSON 接口
 * （/api/indicators）都原样返回，只有出错时才走到这里。
 */
@RestControllerAdvice
public class DataPlatformExceptionHandler {

    private static final Logger logger = LoggerFactory.getLogger(DataPlatformExceptionHandler.class);

    /** 业务异常。BizException 的 code 就是期望的 HTTP 状态码；不在已知范围时按 400 处理。 */
    @ExceptionHandler(BizException.class)
    public Mono<ResponseEntity<ApiErrorRsp>> handleBiz(
            BizException e, ServerWebExchange exchange) {
        int code = e.getCode();
        HttpStatus status = switch (code) {
            case 400, 401, 403, 404, 405, 409, 429 -> HttpStatus.valueOf(code);
            case 500 -> HttpStatus.INTERNAL_SERVER_ERROR;
            default -> HttpStatus.BAD_REQUEST;
        };
        if (status.is5xxServerError()) {
            logger.error("业务异常被判为服务端错误: code={}, msg={}", code, e.getMessage(), e);
        } else {
            logger.warn("业务异常: code={}, msg={}, path={}",
                    code, e.getMessage(), exchange.getRequest().getPath().value());
        }
        return Mono.just(ResponseEntity.status(status)
                .body(new ApiErrorRsp(
                        status.value(), e.getMessage(), exchange.getRequest().getPath().value())));
    }

    /**
     * 站点标识在请求头/参数/请求体之间不一致（ProjectScope 抛出的就是这一类）。
     *
     * <p>单独处理而不是并进下面的兜底：这类错误必须让人一眼看出「是站点写串了」，
     * 不能混进「请求格式不正确」里。
     */
    @ExceptionHandler(IllegalArgumentException.class)
    public Mono<ResponseEntity<ApiErrorRsp>> handleBadArgument(
            IllegalArgumentException e, ServerWebExchange exchange) {
        logger.warn("参数错误: {}, path={}",
                e.getMessage(), exchange.getRequest().getPath().value());
        return Mono.just(badRequest(e.getMessage(), exchange));
    }

    @ExceptionHandler(ServerWebInputException.class)
    public Mono<ResponseEntity<ApiErrorRsp>> handleMalformedRequest(
            ServerWebInputException e, ServerWebExchange exchange) {
        logger.warn("请求格式错误: {}, path={}",
                e.getMessage(), exchange.getRequest().getPath().value());
        return Mono.just(badRequest(
                "请求格式不正确，请检查请求体和字段类型",
                exchange));
    }

    /** 上游 Magic API 返回体不符合契约时给出可定位的 502，而不是“系统异常”。 */
    @ExceptionHandler(MagicPayloadException.class)
    public Mono<ResponseEntity<ApiErrorRsp>> handleUpstreamPayload(
            MagicPayloadException e, ServerWebExchange exchange) {
        String path = exchange.getRequest().getPath().value();
        logger.warn("上游数据源返回异常: {}, path={}", e.getMessage(), path);
        return Mono.just(ResponseEntity.status(HttpStatus.BAD_GATEWAY)
                .body(new ApiErrorRsp(
                        HttpStatus.BAD_GATEWAY.value(),
                        "上游数据源返回异常：" + safeMessage(e, "响应内容不符合预期"),
                        path)));
    }

    @ExceptionHandler(AccessDeniedException.class)
    public Mono<ResponseEntity<ApiErrorRsp>> handleAccessDenied(
            AccessDeniedException e, ServerWebExchange exchange) {
        String path = exchange.getRequest().getPath().value();
        logger.warn("无权限访问: {}, path={}", e.getMessage(), path);
        return Mono.just(ResponseEntity.status(HttpStatus.FORBIDDEN)
                .body(new ApiErrorRsp(
                        HttpStatus.FORBIDDEN.value(), "无权限执行该操作", path)));
    }

    /**
     * 路径没有对应的处理器或静态资源。Spring 6.1+ 对未匹配路径抛的是 {@code NoResourceFoundException}，
     * 它下面那行 "No static resource xxx" 的日志就是这么来的。
     *
     * <p>必须单独接住：末尾的 {@code @ExceptionHandler(Exception.class)} 兜底会把它当成"未处理异常"
     * 返回 500 —— 于是"路径写错了"看起来像"服务端崩了"（实测 {@code /ping}、{@code /api/accounts} 都是 500）。
     *
     * <p>只记 debug：这类请求大多是扫描器或手抖，记 ERROR 会把真问题淹掉；
     * 状态码加上响应体里的 path 已经够定位了。
     */
    @ExceptionHandler(NoResourceFoundException.class)
    public Mono<ResponseEntity<ApiErrorRsp>> handleNotFound(
            NoResourceFoundException e, ServerWebExchange exchange) {
        String path = exchange.getRequest().getPath().value();
        logger.debug("接口不存在: {}, path={}", e.getMessage(), path);
        return Mono.just(ResponseEntity.status(HttpStatus.NOT_FOUND)
                .body(new ApiErrorRsp(HttpStatus.NOT_FOUND.value(),
                        "接口不存在：" + path, path)));
    }

    /**
     * 路径对、方法不对（例如对 {@code /api/indicators/{id}} 打 PATCH）。
     * 与 404 同一个根因：不单独接住就会被兜底吞成 500。
     */
    @ExceptionHandler(MethodNotAllowedException.class)
    public Mono<ResponseEntity<ApiErrorRsp>> handleMethodNotSupported(
            MethodNotAllowedException e, ServerWebExchange exchange) {
        String path = exchange.getRequest().getPath().value();
        logger.warn("请求方法不支持: {}, path={}", e.getMessage(), path);
        return Mono.just(ResponseEntity.status(HttpStatus.METHOD_NOT_ALLOWED)
                .body(new ApiErrorRsp(HttpStatus.METHOD_NOT_ALLOWED.value(),
                        "请求方法不支持：" + exchange.getRequest().getMethod(), path)));
    }

    /** 兜底：完整异常只进日志，页面只返回通用提示与错误编号。 */
    @ExceptionHandler(Exception.class)
    public Mono<ResponseEntity<ApiErrorRsp>> handleUnknown(
            Exception e, ServerWebExchange exchange) {
        String path = exchange.getRequest().getPath().value();
        String errorId = shortErrorId();
        logger.error("未处理异常, errorId={}, path={}", errorId, path, e);
        return Mono.just(ResponseEntity.status(HttpStatus.INTERNAL_SERVER_ERROR)
                .body(new ApiErrorRsp(HttpStatus.INTERNAL_SERVER_ERROR.value(),
                        "服务暂时不可用，请稍后重试（错误编号：" + errorId + "）", path)));
    }

    @ExceptionHandler(ResponseStatusException.class)
    public Mono<ResponseEntity<ApiErrorRsp>> handleResponseStatus(
            ResponseStatusException e, ServerWebExchange exchange) {
        String path = exchange.getRequest().getPath().value();
        int status = e.getStatusCode().value();
        return Mono.just(ResponseEntity.status(status)
                .body(new ApiErrorRsp(status, e.getReason(), path)));
    }

    private static ResponseEntity<ApiErrorRsp> badRequest(
            String message, ServerWebExchange exchange) {
        return ResponseEntity.status(HttpStatus.BAD_REQUEST)
                .body(new ApiErrorRsp(
                        HttpStatus.BAD_REQUEST.value(), message,
                        exchange.getRequest().getPath().value()));
    }

    private static String safeMessage(Throwable error, String fallback) {
        Throwable current = error;
        String message = null;
        while (current != null) {
            if (current.getMessage() != null && !current.getMessage().isBlank()) {
                message = current.getMessage();
            }
            current = current.getCause();
        }
        if (message == null || message.isBlank()) {
            return fallback;
        }
        String singleLine = message.replaceAll("[\\r\\n]+", " ").trim();
        return singleLine.length() <= 240 ? singleLine : singleLine.substring(0, 240) + "...";
    }

    private static String shortErrorId() {
        return UUID.randomUUID().toString().replace("-", "").substring(0, 8);
    }
}

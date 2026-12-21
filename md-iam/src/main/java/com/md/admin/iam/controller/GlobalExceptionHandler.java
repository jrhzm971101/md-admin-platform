package com.md.admin.iam.controller;

import com.md.admin.common.core.api.R;
import com.md.admin.common.core.api.ResultCode;
import com.md.admin.common.core.exception.BizException;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;
import org.springframework.web.reactive.resource.NoResourceFoundException;
import org.springframework.web.server.MethodNotAllowedException;
import org.springframework.web.server.ResponseStatusException;
import org.springframework.web.server.ServerWebInputException;

import java.util.UUID;

/**
 * 统一异常出口。
 *
 * <p>这里把业务码**落到真正的 HTTP 状态**上（原来一律 200，业务码只写在 body 里）。
 * 原因是实测踩过：前端只要写了 {@code if (!response.ok) 报错}，就会把"用户名或密码错误"
 * 当成登录成功，拿着 {@code data=null} 去写本地存储 —— 症状是"页面跳过去了又弹回登录页，
 * 且没有任何提示"，极难定位。带 HTTP 状态码之后，任何遵循 HTTP 语义的客户端（含网关、
 * curl、Postman）都能一眼看出失败，body 里的 {@code code} 保持原样以兼容老调用方。
 */
@RestControllerAdvice
public class GlobalExceptionHandler {

    private static final Logger log = LoggerFactory.getLogger(GlobalExceptionHandler.class);

    @ExceptionHandler(BizException.class)
    public ResponseEntity<R<Void>> biz(BizException e) {
        int status = httpStatusOf(e.getCode());
        if (status >= 500) {
            log.error("业务异常（5xx）: {}", e.getMessage(), e);
        } else {
            log.warn("业务异常: code={} msg={}", e.getCode(), e.getMessage());
        }
        return ResponseEntity.status(status).body(R.fail(e.getCode(), e.getMessage()));
    }

    @ExceptionHandler(IllegalArgumentException.class)
    public ResponseEntity<R<Void>> badArgument(IllegalArgumentException e) {
        log.warn("参数错误: {}", e.getMessage());
        return ResponseEntity.badRequest()
                .body(R.fail(ResultCode.BAD_REQUEST.code(), safeMessage(e, "请求参数错误")));
    }

    @ExceptionHandler(ServerWebInputException.class)
    public ResponseEntity<R<Void>> malformed(ServerWebInputException e) {
        log.warn("请求格式错误: {}", e.getMessage());
        return ResponseEntity.badRequest()
                .body(R.fail(ResultCode.BAD_REQUEST.code(),
                        "请求格式不正确，请检查请求体 JSON 与字段类型"));
    }

    @ExceptionHandler(AccessDeniedException.class)
    public ResponseEntity<R<Void>> accessDenied(AccessDeniedException e) {
        log.warn("无权限访问: {}", e.getMessage());
        return ResponseEntity.status(HttpStatus.FORBIDDEN)
                .body(R.fail(ResultCode.FORBIDDEN.code(), "无权限执行该操作"));
    }

    @ExceptionHandler(DataIntegrityViolationException.class)
    public ResponseEntity<R<Void>> conflict(DataIntegrityViolationException e) {
        log.warn("数据冲突: {}", safeMessage(e, "数据冲突"));
        return ResponseEntity.status(HttpStatus.CONFLICT)
                .body(R.fail(HttpStatus.CONFLICT.value(),
                        "数据冲突：请检查用户名、角色或关联数据是否重复"));
    }

    @ExceptionHandler(MethodNotAllowedException.class)
    public ResponseEntity<R<Void>> methodNotAllowed(MethodNotAllowedException e) {
        return ResponseEntity.status(HttpStatus.METHOD_NOT_ALLOWED)
                .body(R.fail(HttpStatus.METHOD_NOT_ALLOWED.value(), "请求方法不支持"));
    }

    @ExceptionHandler(NoResourceFoundException.class)
    public ResponseEntity<R<Void>> notFound(NoResourceFoundException e) {
        return ResponseEntity.status(HttpStatus.NOT_FOUND)
                .body(R.fail(ResultCode.NOT_FOUND.code(), "请求的接口不存在"));
    }

    @ExceptionHandler(ResponseStatusException.class)
    public ResponseEntity<R<Void>> responseStatus(ResponseStatusException e) {
        int status = e.getStatusCode().value();
        String message = e.getReason();
        if (message == null || message.isBlank()) {
            message = status == 401 ? "未登录或登录已过期，请重新登录"
                    : status == 403 ? "无权限执行该操作" : "请求处理失败";
        }
        return ResponseEntity.status(status).body(R.fail(status, message));
    }

    @ExceptionHandler(Exception.class)
    public ResponseEntity<R<Void>> unknown(Exception e) {
        String errorId = shortErrorId();
        log.error("未处理异常 errorId={}", errorId, e);
        return ResponseEntity.status(HttpStatus.INTERNAL_SERVER_ERROR).body(
                R.fail(ResultCode.INTERNAL_ERROR.code(),
                        "服务暂时不可用，请稍后重试（错误编号：" + errorId + "）"));
    }

    /**
     * 4xx/5xx 范围内的业务码直接当 HTTP 状态用；其余（1000 这类纯业务码）落 400。
     * 不认识的码一律 400 而不是 200：宁可让客户端知道"这次请求没成功"。
     */
    private static int httpStatusOf(int code) {
        if (code >= 400 && code <= 599) {
            return code;
        }
        return HttpStatus.BAD_REQUEST.value();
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

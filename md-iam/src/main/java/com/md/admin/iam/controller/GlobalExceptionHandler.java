package com.md.admin.iam.controller;

import com.md.admin.common.core.api.R;
import com.md.admin.common.core.api.ResultCode;
import com.md.admin.common.core.exception.BizException;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;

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

    @ExceptionHandler(Exception.class)
    public ResponseEntity<R<Void>> unknown(Exception e) {
        log.error("未处理异常", e);
        return ResponseEntity.status(HttpStatus.INTERNAL_SERVER_ERROR).body(R.fail(ResultCode.INTERNAL_ERROR));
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
}

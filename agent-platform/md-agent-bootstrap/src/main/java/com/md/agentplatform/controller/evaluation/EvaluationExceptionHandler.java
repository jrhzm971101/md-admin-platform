package com.md.agentplatform.controller.evaluation;

import org.springframework.http.HttpStatus;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;
import org.springframework.web.server.ServerWebInputException;

import java.util.Map;

/** 评测输入错误统一返回可展示的 400，而不是落到默认 500。 */
@RestControllerAdvice(assignableTypes = EvaluationController.class)
public class EvaluationExceptionHandler {

    @ExceptionHandler({IllegalArgumentException.class, ServerWebInputException.class})
    public org.springframework.http.ResponseEntity<Map<String, String>> badRequest(Exception error) {
        String message = error.getMessage() == null ? "评测请求不合法" : error.getMessage();
        return org.springframework.http.ResponseEntity.status(HttpStatus.BAD_REQUEST)
                .body(Map.of("error", message));
    }

    @ExceptionHandler(DuplicateKeyException.class)
    public org.springframework.http.ResponseEntity<Map<String, String>> conflict(
            DuplicateKeyException error) {
        return org.springframework.http.ResponseEntity.status(HttpStatus.CONFLICT)
                .body(Map.of("error", "评测案例 Key 已存在，请换一个业务 Key"));
    }
}

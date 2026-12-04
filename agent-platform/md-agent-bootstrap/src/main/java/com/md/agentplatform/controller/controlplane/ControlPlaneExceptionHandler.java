package com.md.agentplatform.controller.controlplane;

import com.md.agentplatform.server.agent.AgentAdminException;
import com.md.agentplatform.server.controlplane.store.ControlPlaneValidationException;
import com.md.agentplatform.server.dataaccess.ResourceAuthorizationException;
import com.md.agentplatform.server.resource.ResourceAdminException;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 控制面写接口的异常翻译 —— 把领域异常翻译成 HTTP 状态码与页面能直接渲染的 body。
 *
 * <h2>为什么校验失败必须是 400 + 逐条列表</h2>
 * {@link ControlPlaneValidationException} 是"收集式"的（一次带全部问题，见它的类注释）。
 * 如果这里只回一句 {@code e.getMessage()}，那个收集能力就白费了 ——
 * 页面想逐条标红就要自己去拆分号。所以原样把 {@code violations} 数组带回去。
 *
 * <h2>为什么不在每个 handler 里 try/catch</h2>
 * 写接口有十几个，逐个包 try 必然漏。集中在这里翻译，控制器里就只剩"业务分支"
 * （404 / 409 那些要看具体状态的分支留在控制器里，它们不是异常，是正常返回值）。
 */
@RestControllerAdvice
public class ControlPlaneExceptionHandler {

    private static final Logger log = LoggerFactory.getLogger(ControlPlaneExceptionHandler.class);

    /** 校验失败 → 400，body 里带全部问题条目。 */
    @ExceptionHandler(ControlPlaneValidationException.class)
    public ResponseEntity<Map<String, Object>> handleValidation(ControlPlaneValidationException e) {
        List<String> violations = e.getViolations();
        log.warn("[ControlPlane] 校验失败({} 条): {}", violations.size(), violations);
        return ResponseEntity.badRequest().body(Map.of(
                "error", "校验未通过（" + violations.size() + " 条）",
                "violations", violations));
    }

    /** 平台权限或资源范围不足 → 403，body 说明缺哪类权限/资源。 */
    @ExceptionHandler(ResourceAuthorizationException.class)
    public ResponseEntity<Map<String, Object>> handleAuthorization(ResourceAuthorizationException e) {
        log.warn("[Authorization] {} code={} detail={}", e.getMessage(), e.code(), e.detail());
        return ResponseEntity.status(403).body(Map.of(
                "error", e.getMessage(),
                "code", e.code(),
                "detail", e.detail()));
    }

    /** Agent 管理用例的可预期业务失败：404 或冲突。 */
    @ExceptionHandler(AgentAdminException.class)
    public ResponseEntity<Map<String, Object>> handleAgentAdmin(AgentAdminException e) {
        HttpStatus status = e.kind() == AgentAdminException.Kind.NOT_FOUND
                ? HttpStatus.NOT_FOUND
                : HttpStatus.CONFLICT;
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("error", e.getMessage());
        body.putAll(e.details());
        return ResponseEntity.status(status).body(body);
    }

    /** 能力资源管理的可预期业务失败：404 或冲突。 */
    @ExceptionHandler(ResourceAdminException.class)
    public ResponseEntity<Map<String, Object>> handleResourceAdmin(ResourceAdminException e) {
        HttpStatus status = e.kind() == ResourceAdminException.Kind.NOT_FOUND
                ? HttpStatus.NOT_FOUND
                : HttpStatus.CONFLICT;
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("error", e.getMessage());
        body.putAll(e.details());
        return ResponseEntity.status(status).body(body);
    }
}

package com.md.agentplatform.controller.controlplane;

import com.md.agentplatform.server.agent.AgentAdminException;
import com.md.agentplatform.server.chat.ApprovalAuthorizationException;
import com.md.agentplatform.server.chat.ApprovalResumeDispatchException;
import com.md.agentplatform.model.common.exception.ControlPlaneValidationException;
import com.md.agentplatform.server.dataaccess.ResourceAuthorizationException;
import com.md.agentplatform.server.resource.ResourceAdminException;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpStatus;
import org.springframework.http.HttpStatusCode;
import org.springframework.http.ResponseEntity;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.RestControllerAdvice;
import org.springframework.web.reactive.resource.NoResourceFoundException;
import org.springframework.web.server.MethodNotAllowedException;
import org.springframework.web.server.ResponseStatusException;
import org.springframework.web.server.ServerWebInputException;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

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
        return authorizationResponse(e);
    }

    /** 工具审批人资格不足：保留审批错误码，避免被最终兜底翻译成系统内部错误。 */
    @ExceptionHandler(ApprovalAuthorizationException.class)
    public ResponseEntity<Map<String, Object>> handleApprovalAuthorization(
            ApprovalAuthorizationException e) {
        log.warn("[Approval] 无权处理工具审批 code={} message={}", e.code(), e.getMessage());
        return ResponseEntity.status(HttpStatus.FORBIDDEN).body(Map.of(
                "error", e.getMessage(),
                "code", e.code()));
    }

    /** 审批已落库但后台任务提交失败，返回可重试的 503 与具体原因。 */
    @ExceptionHandler(ApprovalResumeDispatchException.class)
    public ResponseEntity<Map<String, Object>> handleApprovalDispatch(
            ApprovalResumeDispatchException e) {
        log.error("[Approval] {}", e.getMessage(), e);
        return ResponseEntity.status(HttpStatus.SERVICE_UNAVAILABLE).body(Map.of(
                "error", e.getMessage(),
                "code", "APPROVAL_RESUME_DISPATCH_FAILED"));
    }

    /**
     * Spring Security 方法级校验失败（@PreAuthorize / 平台方法权限）统一转 403。
     *
     * <p>表达式内部抛出的 ResourceAuthorizationException 可能被框架包装成
     * AccessDeniedException；这里沿 cause 链解包，保留具体缺失的资源或权限码，避免落到
     * WebFlux 默认 500 页面。
     */
    @ExceptionHandler(AccessDeniedException.class)
    public ResponseEntity<Map<String, Object>> handleAccessDenied(AccessDeniedException e) {
        ResourceAuthorizationException cause = findCause(e, ResourceAuthorizationException.class);
        if (cause != null) {
            return authorizationResponse(cause);
        }
        log.warn("[Authorization] Access denied: {}", e.getMessage());
        return ResponseEntity.status(HttpStatus.FORBIDDEN).body(Map.of(
                "error", "无权限执行该操作",
                "code", "ACCESS_DENIED"));
    }

    /** 服务层显式 401/403，以及其他 ResponseStatusException 的稳定 JSON 形状。 */
    @ExceptionHandler(ResponseStatusException.class)
    public ResponseEntity<Map<String, Object>> handleResponseStatus(ResponseStatusException e) {
        HttpStatusCode status = e.getStatusCode();
        String message = e.getReason();
        if (message == null || message.isBlank()) {
            message = status.value() == 401
                    ? "未登录或登录已过期，请重新登录"
                    : status.value() == 403 ? "无权限执行该操作" : "请求处理失败";
        }
        String code = status.value() == 401
                ? "AUTHENTICATION_REQUIRED"
                : status.value() == 403 ? "ACCESS_DENIED" : "REQUEST_FAILED";
        if (status.value() == 401 || status.value() == 403) {
            log.warn("[Authorization] status={} message={}", status.value(), message);
        }
        return ResponseEntity.status(status).body(Map.of(
                "error", message,
                "code", code));
    }

    /** 业务代码主动抛出的参数/状态约束错误。 */
    @ExceptionHandler(IllegalArgumentException.class)
    public ResponseEntity<Map<String, Object>> handleBadArgument(IllegalArgumentException e) {
        String message = safeMessage(e, "请求参数错误");
        log.warn("[Request] 参数错误: {}", message);
        return ResponseEntity.badRequest().body(Map.of(
                "error", message,
                "code", "BAD_REQUEST"));
    }

    @ExceptionHandler(ServerWebInputException.class)
    public ResponseEntity<Map<String, Object>> handleMalformedRequest(ServerWebInputException e) {
        log.warn("[Request] 请求格式错误: {}", e.getMessage());
        return ResponseEntity.badRequest().body(Map.of(
                "error", "请求格式不正确，请检查请求体和字段类型",
                "code", "BAD_REQUEST"));
    }

    @ExceptionHandler(MethodNotAllowedException.class)
    public ResponseEntity<Map<String, Object>> handleMethodNotAllowed(MethodNotAllowedException e) {
        return ResponseEntity.status(HttpStatus.METHOD_NOT_ALLOWED).body(Map.of(
                "error", "请求方法不支持",
                "code", "METHOD_NOT_ALLOWED"));
    }

    @ExceptionHandler(NoResourceFoundException.class)
    public ResponseEntity<Map<String, Object>> handleNotFound(NoResourceFoundException e) {
        return ResponseEntity.status(HttpStatus.NOT_FOUND).body(Map.of(
                "error", "请求的接口不存在",
                "code", "NOT_FOUND"));
    }

    /** 唯一键、外键等数据冲突：不要把数据库堆栈抛给页面，但保留“数据冲突”语义。 */
    @ExceptionHandler(DataIntegrityViolationException.class)
    public ResponseEntity<Map<String, Object>> handleDataConflict(DataIntegrityViolationException e) {
        log.warn("[Data] 数据约束冲突: {}", safeMessage(e, "数据冲突"));
        return ResponseEntity.status(HttpStatus.CONFLICT).body(Map.of(
                "error", "数据冲突：请检查唯一字段、必填字段或关联数据",
                "code", "DATA_CONFLICT"));
    }

    /** 最终兜底：完整异常只进日志，页面只拿通用提示与错误编号。 */
    @ExceptionHandler(Exception.class)
    public ResponseEntity<Map<String, Object>> handleUnknown(Exception e) {
        String errorId = shortErrorId();
        log.error("[Unhandled] errorId={} {}", errorId, e.getMessage(), e);
        return ResponseEntity.status(HttpStatus.INTERNAL_SERVER_ERROR).body(Map.of(
                "error", "服务暂时不可用，请稍后重试（错误编号：" + errorId + "）",
                "code", "INTERNAL_ERROR",
                "errorId", errorId));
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

    private static ResponseEntity<Map<String, Object>> authorizationResponse(
            ResourceAuthorizationException e) {
        log.warn("[Authorization] {} code={} detail={}", e.getMessage(), e.code(), e.detail());
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("error", e.getMessage());
        body.put("code", e.code());
        body.put("detail", e.detail());
        return ResponseEntity.status(HttpStatus.FORBIDDEN).body(body);
    }

    private static <T extends Throwable> T findCause(Throwable error, Class<T> type) {
        Throwable current = error;
        while (current != null) {
            if (type.isInstance(current)) {
                return type.cast(current);
            }
            current = current.getCause();
        }
        return null;
    }

    private static String shortErrorId() {
        return UUID.randomUUID().toString().replace("-", "").substring(0, 8);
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
}

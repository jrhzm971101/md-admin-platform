package com.md.agentplatform.controller.controlplane;

import com.md.agentplatform.model.dataaccess.model.DataRoleResourceType;
import com.md.agentplatform.server.chat.ApprovalAuthorizationException;
import com.md.agentplatform.server.chat.ApprovalResumeDispatchException;
import com.md.agentplatform.server.dataaccess.ResourceAuthorizationException;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.web.server.ResponseStatusException;

import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ControlPlaneExceptionHandlerTest {

    private final ControlPlaneExceptionHandler handler = new ControlPlaneExceptionHandler();

    @Test
    void genericAccessDeniedBecomesReadableForbiddenResponse() {
        ResponseEntity<Map<String, Object>> response =
                handler.handleAccessDenied(new AccessDeniedException("method denied"));

        assertEquals(HttpStatus.FORBIDDEN, response.getStatusCode());
        assertEquals("无权限执行该操作", response.getBody().get("error"));
        assertEquals("ACCESS_DENIED", response.getBody().get("code"));
    }

    @Test
    void wrappedResourceAuthorizationKeepsSpecificReason() {
        ResourceAuthorizationException cause =
                ResourceAuthorizationException.resource(
                        DataRoleResourceType.AGENT, "delete_agent");

        ResponseEntity<Map<String, Object>> response =
                handler.handleAccessDenied(new AccessDeniedException("denied", cause));

        assertEquals(HttpStatus.FORBIDDEN, response.getStatusCode());
        assertEquals("RESOURCE_ACCESS_DENIED", response.getBody().get("code"));
        assertEquals(cause.getMessage(), response.getBody().get("error"));
    }

    @Test
    void responseStatusForbiddenUsesStandardJsonBody() {
        ResponseEntity<Map<String, Object>> response = handler.handleResponseStatus(
                new ResponseStatusException(HttpStatus.FORBIDDEN, "只能删除自己的文档"));

        assertEquals(HttpStatus.FORBIDDEN, response.getStatusCode());
        assertEquals("只能删除自己的文档", response.getBody().get("error"));
        assertEquals("ACCESS_DENIED", response.getBody().get("code"));
    }

    @Test
    void illegalArgumentBecomesSpecificBadRequest() {
        ResponseEntity<Map<String, Object>> response =
                handler.handleBadArgument(new IllegalArgumentException("RPM/TPM 上限不能为负数"));

        assertEquals(HttpStatus.BAD_REQUEST, response.getStatusCode());
        assertEquals("RPM/TPM 上限不能为负数", response.getBody().get("error"));
        assertEquals("BAD_REQUEST", response.getBody().get("code"));
    }

    @Test
    void approvalAuthorizationKeepsExplicitBusinessCode() {
        ResponseEntity<Map<String, Object>> response =
                handler.handleApprovalAuthorization(ApprovalAuthorizationException.adminRequired());

        assertEquals(HttpStatus.FORBIDDEN, response.getStatusCode());
        assertEquals("ADMIN_APPROVAL_REQUIRED", response.getBody().get("code"));
        assertEquals("该工具调用必须由管理员审批，当前用户不能自行确认",
                response.getBody().get("error"));
    }

    @Test
    void approvalDispatchFailureIsReportedAsRetryableServiceUnavailable() {
        ResponseEntity<Map<String, Object>> response = handler.handleApprovalDispatch(
                new ApprovalResumeDispatchException(
                        "审批已保存，但后台恢复任务暂时无法启动，请稍后重试", null));

        assertEquals(HttpStatus.SERVICE_UNAVAILABLE, response.getStatusCode());
        assertEquals("APPROVAL_RESUME_DISPATCH_FAILED", response.getBody().get("code"));
        assertEquals("审批已保存，但后台恢复任务暂时无法启动，请稍后重试",
                response.getBody().get("error"));
    }

    @Test
    void unknownExceptionUsesGenericMessageWithoutLeakingCause() {
        ResponseEntity<Map<String, Object>> response =
                handler.handleUnknown(new IllegalStateException("模型装配超时"));

        assertEquals(HttpStatus.INTERNAL_SERVER_ERROR, response.getStatusCode());
        assertEquals("INTERNAL_ERROR", response.getBody().get("code"));
        String error = String.valueOf(response.getBody().get("error"));
        assertTrue(error.startsWith("服务暂时不可用，请稍后重试（错误编号："));
        assertFalse(error.contains("模型装配超时"));
        assertNotNull(response.getBody().get("errorId"));
    }
}

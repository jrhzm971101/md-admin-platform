package com.md.agentplatform.controller.chat;

import com.md.agentplatform.server.chat.ChatStreamService;
import com.md.agentplatform.server.chat.ToolApprovalView;
import com.md.agentplatform.server.chat.ToolConfirmationDecision;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import reactor.core.publisher.Mono;

import java.util.Collection;
import java.util.List;
import java.util.Map;

/**
 * 工具审批中心。
 *
 * <p>当前版本管理进程内待确认请求：列表来自 {@code PendingConfirmationStore}，
 * 审批后仍以原申请人、原会话恢复 Agent 执行。持久化工单与重启恢复属于后续增强。
 */
@RestController
@RequestMapping("/api/tool-approvals")
public class ToolApprovalController {

    private final ChatStreamService chatService;
    private final AgentChatController chatController;
    private final boolean securityEnabled;

    public ToolApprovalController(
            ChatStreamService chatService,
            AgentChatController chatController,
            @Value("${md.security.enabled:false}") boolean securityEnabled) {
        this.chatService = chatService;
        this.chatController = chatController;
        this.securityEnabled = securityEnabled;
    }

    @GetMapping
    public ResponseEntity<?> list(@AuthenticationPrincipal Jwt jwt) {
        if (!canReview(jwt)) {
            return error(HttpStatus.FORBIDDEN, "缺少 approval:review 权限");
        }
        return ResponseEntity.ok(chatService.pendingApprovals());
    }

    @PostMapping(value = "/{confirmationId}/decision", produces = MediaType.TEXT_EVENT_STREAM_VALUE)
    public ResponseEntity<?> decide(
            @PathVariable String confirmationId,
            @RequestBody ApprovalDecisionRequest request,
            @AuthenticationPrincipal Jwt jwt,
            @RequestHeader(value = "X-Operator", required = false) String operator) {
        if (!canReview(jwt)) {
            return error(HttpStatus.FORBIDDEN, "缺少 approval:review 权限");
        }
        if (request == null || request.decisions() == null || request.decisions().isEmpty()) {
            return error(HttpStatus.BAD_REQUEST, "至少提交一条工具审批决定");
        }
        List<ToolConfirmationDecision> decisions = request.decisions().stream()
                .map(item -> new ToolConfirmationDecision(
                        item.toolCallId(), item.approved(), false))
                .toList();
        String actor = jwt == null || jwt.getSubject() == null || jwt.getSubject().isBlank()
                ? operator
                : jwt.getSubject();
        try {
            return ResponseEntity.ok(chatController.streamFrames(
                    chatService.decideApproval(confirmationId, decisions, actor)));
        } catch (IllegalArgumentException e) {
            return error(HttpStatus.BAD_REQUEST, e.getMessage());
        }
    }

    /**
     * md.security.enabled=false 时保持本地开发可用；开启后要求 SUPER_ADMIN 或
     * Agent 平台的 approval:review 权限。
     */
    private boolean canReview(Jwt jwt) {
        if (!securityEnabled) {
            return true;
        }
        if (jwt == null) {
            return false;
        }
        if ("SUPER_ADMIN".equals(jwt.getClaimAsString("role"))) {
            return true;
        }
        Object claim = jwt.getClaims().get("platform_permissions");
        if (!(claim instanceof Map<?, ?> platforms)) {
            return false;
        }
        Object agent = platforms.get("agent");
        return agent instanceof Collection<?> permissions
                && permissions.stream().map(String::valueOf).anyMatch("approval:review"::equals);
    }

    private static ResponseEntity<Map<String, String>> error(HttpStatus status, String message) {
        return ResponseEntity.status(status)
                .contentType(MediaType.APPLICATION_JSON)
                .body(Map.of("error", message));
    }

    public record ToolDecision(String toolCallId, boolean approved) {
    }

    public record ApprovalDecisionRequest(List<ToolDecision> decisions, String note) {
    }
}

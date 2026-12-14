package com.md.agentplatform.controller.chat;

import com.md.agentplatform.model.chat.request.ApprovalDecisionRequest;
import com.md.agentplatform.server.chat.ChatStreamService;
import com.md.agentplatform.server.chat.ApprovalAuthorizationException;
import com.md.agentplatform.server.chat.ToolConfirmationDecision;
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

import java.util.List;
import java.util.Map;

/**
 * 工具审批中心。
 *
 * <p>待确认请求持久化在 {@code md_agent_confirmation}：列表来自 {@code PendingConfirmationStore}，
 * 审批后仍以原申请人、原会话恢复 Agent 执行；服务重启或请求落到其他副本后工单仍可查询。
 */
@RestController
@RequestMapping("/api/tool-approvals")
public class ToolApprovalController {

    private final ChatStreamService chatService;
    private final AgentChatController chatController;

    public ToolApprovalController(
            ChatStreamService chatService,
            AgentChatController chatController) {
        this.chatService = chatService;
        this.chatController = chatController;
    }

    @GetMapping
    public ResponseEntity<?> list() {
        return ResponseEntity.ok(chatService.pendingApprovals());
    }

    @PostMapping(value = "/{confirmationId}/decision", produces = MediaType.TEXT_EVENT_STREAM_VALUE)
    public ResponseEntity<?> decide(
            @PathVariable String confirmationId,
            @RequestBody ApprovalDecisionRequest request,
            @AuthenticationPrincipal Jwt jwt,
            @RequestHeader(value = "X-Operator", required = false) String operator) {
        if (request == null || request.decisions() == null || request.decisions().isEmpty()) {
            return error(HttpStatus.BAD_REQUEST, "至少提交一条工具审批决定");
        }
        List<ToolConfirmationDecision> decisions = request.decisions().stream()
                .map(item -> new ToolConfirmationDecision(
                        item.toolCallId(), item.approved(), false))
                .toList();
        String username = jwt == null ? null : jwt.getClaimAsString("preferred_username");
        String actor = username == null || username.isBlank() ? operator : username.trim();
        try {
            return ResponseEntity.ok(chatController.streamFrames(
                    chatService.decideApproval(confirmationId, decisions, actor)));
        } catch (ApprovalAuthorizationException e) {
            return error(HttpStatus.FORBIDDEN, e.getMessage());
        } catch (IllegalArgumentException e) {
            return error(HttpStatus.BAD_REQUEST, e.getMessage());
        }
    }

    private static ResponseEntity<Map<String, String>> error(HttpStatus status, String message) {
        return ResponseEntity.status(status)
                .contentType(MediaType.APPLICATION_JSON)
                .body(Map.of("error", message));
    }

}

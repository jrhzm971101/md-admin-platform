package com.md.agentplatform.controller.chat;

import com.md.agentplatform.model.chat.request.ApprovalDecisionRequest;
import com.md.agentplatform.model.chat.response.ToolApprovalDecisionResult;
import com.md.agentplatform.model.chat.response.ToolApprovalView;
import com.md.agentplatform.server.chat.ChatStreamService;
import com.md.agentplatform.server.chat.ToolConfirmationDecision;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;

/**
 * 全局确认收件箱。
 *
 * <p>与审批中心不同，这里面向发起对话的普通用户：返回当前用户所有待确认工单，
 * 包括 Harness 子 Agent 发起、但需要父会话用户确认的工单。前端在应用壳层轮询，
 * 因此用户不在对话页面时也会收到强制弹窗。
 */
@RestController
@RequestMapping("/api/chat-confirmations")
public class ChatConfirmationController {

    private final ChatStreamService chatService;

    public ChatConfirmationController(ChatStreamService chatService) {
        this.chatService = chatService;
    }

    @GetMapping("/pending")
    public List<ToolApprovalView> pending(
            @AuthenticationPrincipal Jwt jwt,
            @RequestHeader(value = "X-Operator", required = false) String operator) {
        return chatService.pendingInboxForUser(actor(jwt, operator));
    }

    @PostMapping("/{confirmationId}/decision")
    public ToolApprovalDecisionResult decide(
            @PathVariable String confirmationId,
            @RequestBody ApprovalDecisionRequest request,
            @AuthenticationPrincipal Jwt jwt,
            @RequestHeader(value = "X-Operator", required = false) String operator) {
        if (request == null || request.decisions() == null || request.decisions().isEmpty()) {
            throw new IllegalArgumentException("至少提交一条工具确认决定");
        }
        List<ToolConfirmationDecision> decisions = request.decisions().stream()
                .map(item -> new ToolConfirmationDecision(
                        item.toolCallId(),
                        item.approved(),
                        Boolean.TRUE.equals(item.applyToolRule())))
                .toList();
        return chatService.submitSelfConfirmation(
                confirmationId, decisions, actor(jwt, operator));
    }

    private static String actor(Jwt jwt, String operator) {
        String username = jwt == null ? null : jwt.getClaimAsString("preferred_username");
        if (username != null && !username.isBlank()) {
            return username.trim();
        }
        return operator == null ? "" : operator.trim();
    }
}

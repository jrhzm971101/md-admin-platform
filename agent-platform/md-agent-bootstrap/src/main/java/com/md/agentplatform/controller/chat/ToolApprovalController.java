package com.md.agentplatform.controller.chat;

import com.md.agentplatform.model.chat.request.ApprovalDecisionRequest;
import com.md.agentplatform.model.chat.response.ToolApprovalDecisionResult;
import com.md.agentplatform.model.chat.response.ToolApprovalView;
import com.md.agentplatform.server.chat.ChatStreamService;
import com.md.agentplatform.server.chat.ToolConfirmationDecision;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;

/**
 * 工具审批中心。
 *
 * <p>待确认请求持久化在 {@code md_agent_confirmation}：列表来自 {@code PendingConfirmationStore}，
 * 审批后仍以原申请人、原会话恢复 Agent 执行；服务重启或请求落到其他副本后工单仍可查询。
 * 列表保留已完成和已过期记录，审批接口只提交决定并立即返回，Agent 在后台继续执行。
 */
@RestController
@RequestMapping("/api/tool-approvals")
public class ToolApprovalController {

    private final ChatStreamService chatService;

    public ToolApprovalController(ChatStreamService chatService) {
        this.chatService = chatService;
    }

    @GetMapping
    public List<ToolApprovalView> list(
            @RequestParam(value = "limit", required = false, defaultValue = "100") int limit) {
        return chatService.approvalHistory(limit);
    }

    @PostMapping("/{confirmationId}/decision")
    public ResponseEntity<ToolApprovalDecisionResult> decide(
            @PathVariable String confirmationId,
            @RequestBody ApprovalDecisionRequest request,
            @AuthenticationPrincipal Jwt jwt,
            @RequestHeader(value = "X-Operator", required = false) String operator) {
        if (request == null || request.decisions() == null || request.decisions().isEmpty()) {
            throw new IllegalArgumentException("至少提交一条工具审批决定");
        }
        List<ToolConfirmationDecision> decisions = request.decisions().stream()
                .map(item -> new ToolConfirmationDecision(
                        item.toolCallId(),
                        item.approved(),
                        Boolean.TRUE.equals(item.applyToolRule())))
                .toList();
        String username = jwt == null ? null : jwt.getClaimAsString("preferred_username");
        String actor = username == null || username.isBlank() ? operator : username.trim();
        return ResponseEntity.status(HttpStatus.OK).body(
                chatService.submitApprovalDecision(
                        confirmationId, decisions, actor, request.note()));
    }

}

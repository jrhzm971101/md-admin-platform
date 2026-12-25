package com.md.agentplatform.server.chat;

import com.md.agentplatform.model.chat.response.ToolApprovalDecisionView;
import com.md.agentplatform.model.chat.response.ToolApprovalView;
import io.agentscope.core.event.ConfirmResult;
import io.agentscope.core.message.ToolUseBlock;
import io.agentscope.core.permission.PermissionBehavior;
import io.agentscope.core.permission.PermissionRule;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.HashSet;

/** 工具确认工单的纯数据转换，不执行 Agent，也不修改工单状态。 */
final class ChatApprovalSupport {

    private ChatApprovalSupport() {
    }

    record ResumePlan(List<ConfirmResult> confirmResults, String replyId) {
    }

    static ResumePlan prepareResume(
            PendingConfirmation pending,
            List<ToolConfirmationDecision> decisions,
            boolean allowApplyToolRule,
            String actor) {
        Map<String, ToolConfirmationDecision> decisionMap = new LinkedHashMap<>();
        for (ToolConfirmationDecision decision : decisions == null
                ? List.<ToolConfirmationDecision>of() : decisions) {
            if (decision == null || decision.toolCallId() == null || decision.toolCallId().isBlank()) {
                throw new IllegalArgumentException("toolCallId 不能为空");
            }
            if (decisionMap.put(decision.toolCallId(), decision) != null) {
                throw new IllegalArgumentException("toolCallId 重复: " + decision.toolCallId());
            }
        }
        Set<String> expectedIds = new HashSet<>();
        for (ToolUseBlock toolCall : pending.toolCalls()) {
            expectedIds.add(toolCall.getId());
            if (!decisionMap.containsKey(toolCall.getId())) {
                throw new IllegalArgumentException("缺少工具调用决定: " + toolCall.getId());
            }
        }
        if (!expectedIds.containsAll(decisionMap.keySet())) {
            throw new IllegalArgumentException("提交了不属于当前确认请求的 toolCallId");
        }

        List<ConfirmResult> results = pending.toolCalls().stream()
                .map(toolCall -> {
                    ToolConfirmationDecision decision = decisionMap.get(toolCall.getId());
                    List<PermissionRule> rules = allowApplyToolRule && decision.approved()
                            && Boolean.TRUE.equals(decision.applyToolRule())
                            ? List.of(new PermissionRule(
                                    toolCall.getName(),
                                    null,
                                    PermissionBehavior.ALLOW,
                                    "user-confirmed"))
                            : List.of();
                    return new ConfirmResult(
                            decision.approved(),
                            toolCall,
                            rules,
                            decision.approved()
                                    ? "approved by " + actor
                                    : "denied by " + actor);
                })
                .toList();
        return new ResumePlan(results, pending.replyId());
    }

    static void validatePending(
            PendingConfirmation pending,
            String agentId,
            String sessionId,
            String userId) {
        if (!pending.agentId().equals(agentId)
                || !pending.sessionId().equals(sessionId)
                || !pending.userId().equals(userId)) {
            throw new IllegalArgumentException("确认请求与当前 Agent、会话或用户不匹配");
        }
    }

    static ToolApprovalView toView(PendingConfirmation pending) {
        return new ToolApprovalView(
                pending.confirmationId(),
                pending.agentId(),
                pending.sessionId(),
                pending.userId(),
                pending.targetAgentName(),
                pending.targetSessionId(),
                pending.approvalMode(),
                pending.runId(),
                pending.replyId(),
                confirmationTools(pending.toolCalls()),
                pending.createdAtMs(),
                pending.expiresAtMs(),
                pending.status(),
                pending.decision(),
                approvalDecisionViews(pending),
                pending.consumedBy(),
                pending.consumedAtMs(),
                pending.decisionNote(),
                pending.consumeMode(),
                pending.resumeStatus(),
                pending.resumeError(),
                pending.resumeStartedAtMs(),
                pending.resumeCompletedAtMs());
    }

    static List<Map<String, Object>> confirmationTools(List<ToolUseBlock> tools) {
        return tools.stream().map(tool -> {
            Map<String, Object> view = new LinkedHashMap<>();
            view.put("toolCallId", tool.getId());
            view.put("name", tool.getName());
            view.put("input", tool.getInput());
            view.put("state", tool.getState() == null ? null : tool.getState().name());
            return view;
        }).toList();
    }

    private static List<ToolApprovalDecisionView> approvalDecisionViews(
            PendingConfirmation pending) {
        Map<String, ToolConfirmationDecision> byCall = new LinkedHashMap<>();
        for (ToolConfirmationDecision decision : pending.decisions()) {
            byCall.put(decision.toolCallId(), decision);
        }
        return pending.toolCalls().stream().map(tool -> {
            ToolConfirmationDecision decision = byCall.get(tool.getId());
            return new ToolApprovalDecisionView(
                    tool.getId(),
                    tool.getName(),
                    decision != null && decision.approved(),
                    decision != null && Boolean.TRUE.equals(decision.applyToolRule()));
        }).toList();
    }
}

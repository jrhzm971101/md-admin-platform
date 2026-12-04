package com.md.agentplatform.model.chat.request;

import java.util.List;

/** 审批中心提交请求。 */
public record ApprovalDecisionRequest(
        List<ApprovalToolDecision> decisions,
        String note) {
}

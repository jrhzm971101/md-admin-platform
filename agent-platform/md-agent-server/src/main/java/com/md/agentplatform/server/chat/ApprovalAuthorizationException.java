package com.md.agentplatform.server.chat;

/** 当前入口没有处理该待确认工单的资格。 */
public class ApprovalAuthorizationException extends RuntimeException {

    private final String code;

    public ApprovalAuthorizationException(String code, String message) {
        super(message);
        this.code = code;
    }

    public String code() {
        return code;
    }

    public static ApprovalAuthorizationException adminRequired() {
        return new ApprovalAuthorizationException(
                "ADMIN_APPROVAL_REQUIRED",
                "该工具调用必须由管理员审批，当前用户不能自行确认");
    }

    public static ApprovalAuthorizationException selfApprovalOnly() {
        return new ApprovalAuthorizationException(
                "SELF_APPROVAL_ONLY",
                "该工具调用只允许申请人自行确认，不能由审批中心代为处理");
    }
}

package com.md.agentplatform.server.chat;

/**
 * 审批决定已落库，但后台恢复任务未能提交到执行器。
 *
 * <p>这是可区分的服务不可用错误：工单会保留为 {@code resume_status=FAILED}，
 * 页面可以明确告诉用户“审批已保存，但 Agent 未能启动”，而不是笼统提示系统错误。
 */
public class ApprovalResumeDispatchException extends RuntimeException {

    public ApprovalResumeDispatchException(String message, Throwable cause) {
        super(message, cause);
    }
}

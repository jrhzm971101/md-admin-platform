package com.md.agentplatform.model.runtime.response;

import com.md.agentplatform.model.runtime.entity.AgentRunExecutionEntity;
import com.md.agentplatform.model.runtime.model.AgentRunExecutionStatus;

/**
 * 前端可见的执行状态投影。
 *
 * <p>不直接返回执行实体：owner 标识、错误堆栈和历史时间字段属于运维细节，
 * 页面只需要判断是否活跃、是否可取消、是否正在停止以及何时进入终态。
 */
public record AgentRunExecutionView(
        String runId,
        String agentId,
        String userId,
        String sessionId,
        String status,
        String statusReason,
        String ownerInstance,
        Long cancelRequestedAtMs,
        Long leaseExpiresAtMs,
        boolean terminal,
        boolean cancellable) {

    public static AgentRunExecutionView of(AgentRunExecutionEntity execution) {
        AgentRunExecutionStatus status = execution.statusAsEnum();
        boolean cancellable = status == AgentRunExecutionStatus.RUNNING
                || status == AgentRunExecutionStatus.WAITING_APPROVAL;
        return new AgentRunExecutionView(
                execution.getRunId(),
                execution.getAgentName(),
                execution.getUserId(),
                execution.getSessionId(),
                status.name(),
                execution.getStatusReason(),
                execution.getOwnerInstance(),
                execution.getCancelRequestedAtMs(),
                execution.getLeaseExpiresAtMs(),
                status.terminal(),
                cancellable);
    }
}

package com.md.agentplatform.model.runtime.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import com.baomidou.mybatisplus.annotation.Version;
import com.md.agentplatform.model.runtime.model.AgentRunExecutionStatus;
import com.md.agentplatform.model.runtime.model.AgentRunSessionKey;
import lombok.Getter;
import lombok.Setter;

/**
 * {@code md_agent_run_execution} 行模型与状态机。
 *
 * <p>这条记录是运行可靠性的控制面：它决定同一会话能否启动新 run、owner 是否仍然存活、
 * 取消请求是否已被接收，以及进程崩溃后遗留的 run 如何被识别。它与
 * {@code md_agent_run} 分工不同：后者是可异步归档的观测数据，本表是同步维护的执行事实。
 *
 * <p>{@code active_session_key} 在活跃状态下等于 {@link #sessionHash}，进入终态时清空。
 * 表上对它建唯一索引，从而保证同一会话最多只有一个活跃 run；MySQL 唯一索引不限制多个
 * {@code NULL}，所以终态历史可以无限保留。
 */
@Getter
@Setter
@TableName("md_agent_run_execution")
public class AgentRunExecutionEntity {

    @TableId(value = "run_id", type = IdType.INPUT)
    private String runId;

    private String agentName;

    private String userId;

    private String sessionId;

    /** 三个身份字段的 SHA-256；用于历史查询和审计，不随状态变化。 */
    private String sessionHash;

    /**
     * 仅在活跃状态写入的摘要，进入终态后置空。
     *
     * <p>唯一索引落在这一列，而不是 {@code session_hash}。
     */
    private String activeSessionKey;

    private String ownerInstance;

    /** 状态枚举名称；列里存字符串，避免枚举序号随代码调整而漂移。 */
    private String status;

    /** 本次 run 使用的 Agent 定义版本或配置摘要；未知时允许为空。 */
    private String definitionRevision;

    /** 当前 owner 的租约截止时间；由 heartbeat 推进。 */
    private Long leaseExpiresAtMs;

    private Long heartbeatAtMs;

    private Long cancelRequestedAtMs;

    private String cancelRequestedBy;

    /** 状态变化原因；取消、失败、孤儿回收等场景的人类可读说明。 */
    private String statusReason;

    private String errorCode;

    private String errorMessage;

    private Long startedAtMs;

    private Long endedAtMs;

    private Long updatedAtMs;

    /** MyBatis-Plus 乐观锁版本，防止两个 owner 同时覆盖状态。 */
    @Version
    private Long version;

    public AgentRunExecutionEntity() {
    }

    /**
     * 创建一条 RUNNING 执行记录。
     *
     * @param leaseExpiresAtMs 必须晚于 {@code nowMs}；0 或更早的值没有抢占意义
     */
    public static AgentRunExecutionEntity start(
            String runId,
            String agentName,
            String userId,
            String sessionId,
            String ownerInstance,
            String definitionRevision,
            long nowMs,
            long leaseExpiresAtMs) {
        requireText(runId, "runId");
        requireText(agentName, "agentName");
        requireText(userId, "userId");
        requireText(sessionId, "sessionId");
        requireText(ownerInstance, "ownerInstance");
        if (nowMs < 0) {
            throw new IllegalArgumentException("nowMs 不能小于 0");
        }
        if (leaseExpiresAtMs <= nowMs) {
            throw new IllegalArgumentException("租约截止时间必须晚于当前时间");
        }

        String sessionHash = AgentRunSessionKey.hash(agentName, userId, sessionId);
        AgentRunExecutionEntity execution = new AgentRunExecutionEntity();
        execution.setRunId(runId.trim());
        execution.setAgentName(agentName.trim());
        execution.setUserId(userId.trim());
        execution.setSessionId(sessionId.trim());
        execution.setSessionHash(sessionHash);
        execution.setActiveSessionKey(sessionHash);
        execution.setOwnerInstance(ownerInstance.trim());
        execution.setStatus(AgentRunExecutionStatus.RUNNING.name());
        execution.setDefinitionRevision(blankToNull(definitionRevision));
        execution.setLeaseExpiresAtMs(leaseExpiresAtMs);
        execution.setHeartbeatAtMs(nowMs);
        execution.setStartedAtMs(nowMs);
        execution.setUpdatedAtMs(nowMs);
        execution.setVersion(0L);
        return execution;
    }

    public AgentRunExecutionStatus statusAsEnum() {
        return AgentRunExecutionStatus.parse(status);
    }

    public boolean terminal() {
        return statusAsEnum().terminal();
    }

    public boolean isLeaseExpired(long nowMs) {
        return !terminal()
                && leaseExpiresAtMs != null
                && leaseExpiresAtMs <= nowMs;
    }

    public void waitForApproval(long nowMs) {
        transitionTo(AgentRunExecutionStatus.WAITING_APPROVAL, nowMs, null);
    }

    /**
     * 暂停执行并延长租约。
     *
     * <p>等待人工确认时事件流已经结束，协调器不会再发送心跳；如果不在这里延长租约，
     * 同会话下一次请求会在几十秒后把仍在等待中的 run 误判成 ORPHANED。
     */
    public void waitForApproval(long nowMs, long leaseExpiresAtMs) {
        transitionTo(AgentRunExecutionStatus.WAITING_APPROVAL, nowMs, null);
        renewLease(nowMs, leaseExpiresAtMs);
    }

    public void resume(long nowMs, long leaseExpiresAtMs, String ownerInstance) {
        requireText(ownerInstance, "ownerInstance");
        transitionTo(AgentRunExecutionStatus.RUNNING, nowMs, null);
        setOwnerInstance(ownerInstance.trim());
        renewLease(nowMs, leaseExpiresAtMs);
    }

    /**
     * 记录取消请求。该方法只把状态推进到 {@code CANCEL_REQUESTED}，不代表执行已经停止。
     */
    public void requestCancel(String actor, String reason, long nowMs) {
        transitionTo(AgentRunExecutionStatus.CANCEL_REQUESTED, nowMs, reason);
        setCancelRequestedAtMs(nowMs);
        setCancelRequestedBy(blankToNull(actor));
    }

    public void markDone(long nowMs) {
        transitionTo(AgentRunExecutionStatus.DONE, nowMs, null);
        setErrorCode(null);
        setErrorMessage(null);
    }

    public void markFailed(long nowMs, String errorCode, String errorMessage) {
        if (blankToNull(errorCode) == null && blankToNull(errorMessage) == null) {
            throw new IllegalArgumentException("失败状态至少需要 errorCode 或 errorMessage");
        }
        transitionTo(AgentRunExecutionStatus.FAILED, nowMs, errorMessage);
        setErrorCode(blankToNull(errorCode));
        setErrorMessage(blankToNull(errorMessage));
    }

    public void markCancelled(long nowMs, String reason) {
        transitionTo(AgentRunExecutionStatus.CANCELLED, nowMs, reason);
    }

    public void markOrphaned(long nowMs, String reason) {
        transitionTo(AgentRunExecutionStatus.ORPHANED, nowMs, reason);
    }

    /**
     * 推进租约。只允许非终态执行续租；续租不改变业务状态。
     */
    public void renewLease(long nowMs, long leaseExpiresAtMs) {
        if (terminal()) {
            throw new IllegalStateException("终态执行不能续租: " + status);
        }
        if (leaseExpiresAtMs <= nowMs) {
            throw new IllegalArgumentException("租约截止时间必须晚于当前时间");
        }
        setHeartbeatAtMs(nowMs);
        setLeaseExpiresAtMs(leaseExpiresAtMs);
        setUpdatedAtMs(nowMs);
    }

    /**
     * 唯一的状态变更入口。
     *
     * <p>状态字段仍提供 setter 供 MyBatis 回填；业务代码必须走这里，不能直接 setStatus。
     */
    public void transitionTo(AgentRunExecutionStatus next, long nowMs, String reason) {
        if (next == null) {
            throw new IllegalArgumentException("目标状态不能为空");
        }
        if (nowMs < 0) {
            throw new IllegalArgumentException("nowMs 不能小于 0");
        }
        AgentRunExecutionStatus current = statusAsEnum();
        if (!current.canTransitionTo(next)) {
            throw new IllegalStateException("非法执行状态流转: " + current + " -> " + next);
        }
        setStatus(next.name());
        setStatusReason(blankToNull(reason));
        setUpdatedAtMs(nowMs);
        if (next.terminal()) {
            setEndedAtMs(nowMs);
            setActiveSessionKey(null);
            setLeaseExpiresAtMs(null);
        }
    }

    private static void requireText(String value, String name) {
        if (value == null || value.isBlank()) {
            throw new IllegalArgumentException(name + " 不能为空");
        }
    }

    private static String blankToNull(String value) {
        return value == null || value.isBlank() ? null : value.trim();
    }
}

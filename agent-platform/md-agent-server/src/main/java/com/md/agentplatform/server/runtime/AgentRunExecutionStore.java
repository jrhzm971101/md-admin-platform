package com.md.agentplatform.server.runtime;

import com.md.agentplatform.model.runtime.entity.AgentRunExecutionEntity;

/**
 * 执行状态持久化边界。
 *
 * <p>协调器只依赖这里，不直接依赖 MyBatis；生产实现负责唯一键竞争、过期租约回收与乐观锁，
 * 测试实现可以在内存中精确模拟多副本竞争。
 */
public interface AgentRunExecutionStore {

    /**
     * 抢占会话并写入 RUNNING 记录。
     *
     * @throws RunAlreadyActiveException 同会话存在未过期活跃执行
     */
    AgentRunExecutionEntity acquire(AgentRunExecutionEntity candidate);

    /** 按 runId 读取执行记录；不存在返回 null。 */
    AgentRunExecutionEntity find(String runId);

    /** 按 agent + user + session 的活跃键查找当前执行；终态返回 null。 */
    AgentRunExecutionEntity findActiveBySessionKey(String activeSessionKey);

    /**
     * 持久化取消请求。
     *
     * @return true = 本次调用把 RUNNING/WAITING_APPROVAL 推进到了 CANCEL_REQUESTED
     */
    boolean requestCancel(String runId, String requestedBy, String reason, long nowMs);

    /** 当前 owner 是否应当中断本地执行。 */
    boolean isCancelRequested(String runId, String ownerInstance);

    /** @return false = 当前 owner 已失去执行权或执行已结束 */
    boolean renewLease(String runId, String ownerInstance, long nowMs, long leaseExpiresAtMs);

    /** 正常完成。 */
    boolean markDone(String runId, String ownerInstance, long nowMs);

    /**
     * 将当前 run 标记为等待人工确认，同时把租约延长到确认单失效之后。
     * 状态仍占用会话，防止审批期间同一会话并发启动第二轮。
     */
    boolean waitForApproval(
            String runId, String ownerInstance, long nowMs, long leaseExpiresAtMs);

    /**
     * 审批后原地恢复同一条 WAITING_APPROVAL 执行记录。
     *
     * @return 恢复后的执行记录；run 不存在、不在等待态或并发恢复失败时返回 null
     */
    AgentRunExecutionEntity resume(
            String runId, String ownerInstance, long nowMs, long leaseExpiresAtMs);

    /** 异常收口。 */
    boolean markFailed(String runId, String ownerInstance, long nowMs,
                       String errorCode, String errorMessage);

    /** 下游取消或显式停止后的收口。 */
    boolean markCancelled(String runId, String ownerInstance, long nowMs, String reason);
}

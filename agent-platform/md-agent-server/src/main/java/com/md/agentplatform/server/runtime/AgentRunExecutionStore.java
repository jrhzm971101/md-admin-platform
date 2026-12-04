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

    /** @return false = 当前 owner 已失去执行权或执行已结束 */
    boolean renewLease(String runId, String ownerInstance, long nowMs, long leaseExpiresAtMs);

    /** 正常完成。 */
    boolean markDone(String runId, String ownerInstance, long nowMs);

    /** 异常收口。 */
    boolean markFailed(String runId, String ownerInstance, long nowMs,
                       String errorCode, String errorMessage);

    /** 下游取消或显式停止后的收口。 */
    boolean markCancelled(String runId, String ownerInstance, long nowMs, String reason);
}

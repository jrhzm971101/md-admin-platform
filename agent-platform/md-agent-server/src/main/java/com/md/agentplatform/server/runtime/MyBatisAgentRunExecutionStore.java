package com.md.agentplatform.server.runtime;

import com.md.agentplatform.model.runtime.entity.AgentRunExecutionEntity;
import com.md.agentplatform.model.runtime.model.AgentRunExecutionStatus;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.stereotype.Repository;

/**
 * 执行状态机在 MySQL 上的实现。
 *
 * <p>同会话串行化不靠进程内锁，而靠 {@code md_agent_run_execution.uk_active_session}：
 * 任何一个副本先插入成功，其他副本都会拿到 DuplicateKeyException。这样服务重启、
 * 水平扩容和同一 JVM 多线程竞争都服从同一个约束。
 */
@Repository
public class MyBatisAgentRunExecutionStore implements AgentRunExecutionStore {

    private static final Logger log = LoggerFactory.getLogger(MyBatisAgentRunExecutionStore.class);
    private static final String LEASE_EXPIRED_REASON = "owner 租约过期，执行被判定为遗留 run";
    private static final String CANCELLED_AFTER_LEASE_REASON = "取消请求已记录，但 owner 失联，执行判定为已取消";

    private final AgentRunExecutionMapper mapper;

    public MyBatisAgentRunExecutionStore(AgentRunExecutionMapper mapper) {
        this.mapper = mapper;
    }

    @Override
    public AgentRunExecutionEntity acquire(AgentRunExecutionEntity candidate) {
        try {
            mapper.insert(candidate);
            return candidate;
        } catch (DuplicateKeyException first) {
            AgentRunExecutionEntity active = mapper.findActiveBySessionKey(candidate.getActiveSessionKey());
            if (active == null) {
                throw new IllegalStateException(
                        "run 无法启动：runId 已存在或执行表存在其他唯一键冲突: " + candidate.getRunId(), first);
            }
            if (!active.isLeaseExpired(candidate.getStartedAtMs())) {
                throw alreadyActive(active);
            }

            AgentRunExecutionStatus staleTarget =
                    active.statusAsEnum() == AgentRunExecutionStatus.CANCEL_REQUESTED
                            ? AgentRunExecutionStatus.CANCELLED
                            : AgentRunExecutionStatus.ORPHANED;
            String reason = staleTarget == AgentRunExecutionStatus.CANCELLED
                    ? CANCELLED_AFTER_LEASE_REASON
                    : LEASE_EXPIRED_REASON;
            int reclaimed = mapper.expireLease(
                    active.getRunId(),
                    active.getActiveSessionKey(),
                    staleTarget.name(),
                    reason,
                    candidate.getStartedAtMs());
            if (reclaimed == 0) {
                AgentRunExecutionEntity raced = mapper.findActiveBySessionKey(candidate.getActiveSessionKey());
                if (raced != null) {
                    throw alreadyActive(raced);
                }
            }

            try {
                mapper.insert(candidate);
                log.warn("[RunExecution] 回收过期租约后启动新 run: staleRun={} newRun={} target={}",
                        active.getRunId(), candidate.getRunId(), staleTarget);
                return candidate;
            } catch (DuplicateKeyException second) {
                AgentRunExecutionEntity raced = mapper.findActiveBySessionKey(candidate.getActiveSessionKey());
                if (raced != null) {
                    throw alreadyActive(raced);
                }
                throw new IllegalStateException(
                        "run 无法启动：runId 已存在或执行表存在其他唯一键冲突: " + candidate.getRunId(), second);
            }
        }
    }

    @Override
    public AgentRunExecutionEntity find(String runId) {
        return runId == null || runId.isBlank() ? null : mapper.selectById(runId.trim());
    }

    @Override
    public AgentRunExecutionEntity findActiveBySessionKey(String activeSessionKey) {
        return activeSessionKey == null || activeSessionKey.isBlank()
                ? null : mapper.findActiveBySessionKey(activeSessionKey.trim());
    }

    @Override
    public boolean requestCancel(String runId, String requestedBy, String reason, long nowMs) {
        return mapper.requestCancel(runId, requestedBy, reason, nowMs) == 1;
    }

    @Override
    public boolean isCancelRequested(String runId, String ownerInstance) {
        AgentRunExecutionEntity current = find(runId);
        return current != null
                && ownerInstance.equals(current.getOwnerInstance())
                && current.statusAsEnum() == AgentRunExecutionStatus.CANCEL_REQUESTED;
    }

    @Override
    public boolean renewLease(String runId, String ownerInstance, long nowMs, long leaseExpiresAtMs) {
        return mapper.renewLease(runId, ownerInstance, nowMs, leaseExpiresAtMs) == 1;
    }

    @Override
    public boolean markDone(String runId, String ownerInstance, long nowMs) {
        return transitionOwned(runId, ownerInstance, current -> current.markDone(nowMs));
    }

    @Override
    public boolean waitForApproval(
            String runId, String ownerInstance, long nowMs, long leaseExpiresAtMs) {
        AgentRunExecutionEntity current = mapper.selectById(runId);
        if (current == null || !ownerInstance.equals(current.getOwnerInstance())
                || current.terminal()) {
            return false;
        }
        if (current.statusAsEnum() == AgentRunExecutionStatus.WAITING_APPROVAL) {
            return true;
        }
        current.waitForApproval(nowMs, leaseExpiresAtMs);
        return mapper.updateTransition(current) == 1;
    }

    @Override
    public AgentRunExecutionEntity resume(
            String runId, String ownerInstance, long nowMs, long leaseExpiresAtMs) {
        AgentRunExecutionEntity current = mapper.selectById(runId);
        if (current == null
                || current.statusAsEnum() != AgentRunExecutionStatus.WAITING_APPROVAL) {
            return null;
        }
        current.resume(nowMs, leaseExpiresAtMs, ownerInstance);
        return mapper.resumeWaiting(current) == 1 ? current : null;
    }

    @Override
    public boolean markFailed(String runId, String ownerInstance, long nowMs,
                              String errorCode, String errorMessage) {
        return transitionOwned(runId, ownerInstance, current ->
                current.markFailed(nowMs, errorCode, errorMessage));
    }

    @Override
    public boolean markCancelled(String runId, String ownerInstance, long nowMs, String reason) {
        return transitionOwned(runId, ownerInstance, current -> {
            if (current.statusAsEnum() != AgentRunExecutionStatus.CANCEL_REQUESTED) {
                current.requestCancel("downstream", reason, nowMs);
            }
            current.markCancelled(nowMs, reason);
        });
    }

    private boolean transitionOwned(
            String runId,
            String ownerInstance,
            java.util.function.Consumer<AgentRunExecutionEntity> mutation) {
        AgentRunExecutionEntity current = mapper.selectById(runId);
        if (current == null) {
            log.warn("[RunExecution] 收口时找不到执行记录: run={}", runId);
            return false;
        }
        if (!ownerInstance.equals(current.getOwnerInstance())) {
            log.warn("[RunExecution] 收口被拒绝：owner 已变化 run={} expected={} actual={}",
                    runId, ownerInstance, current.getOwnerInstance());
            return false;
        }
        if (current.terminal()) {
            return true;
        }
        mutation.accept(current);
        return mapper.updateTransition(current) == 1;
    }

    private static RunAlreadyActiveException alreadyActive(AgentRunExecutionEntity active) {
        return new RunAlreadyActiveException(
                active.getAgentName(),
                active.getUserId(),
                active.getSessionId(),
                active.getRunId(),
                active.getStatus(),
                active.getOwnerInstance(),
                active.getLeaseExpiresAtMs());
    }
}

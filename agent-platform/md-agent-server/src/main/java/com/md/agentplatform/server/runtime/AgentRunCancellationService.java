package com.md.agentplatform.server.runtime;

import com.md.agentplatform.model.runtime.entity.AgentRunExecutionEntity;
import com.md.agentplatform.model.runtime.model.AgentRunExecutionStatus;
import com.md.agentplatform.model.runtime.response.AgentRunExecutionView;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

/**
 * run 状态查询与取消请求入口。
 *
 * <p>取消是幂等命令：
 * <ul>
 *   <li>第一次取消把 RUNNING/WAITING_APPROVAL 推进到 CANCEL_REQUESTED；</li>
 *   <li>重复取消返回当前 CANCEL_REQUESTED 状态，不重复写库；</li>
 *   <li>已经终态时返回终态，不把 CANCELLED 改写回 CANCEL_REQUESTED。</li>
 * </ul>
 */
@Service
public class AgentRunCancellationService {

    private static final Logger log = LoggerFactory.getLogger(AgentRunCancellationService.class);
    private static final String DEFAULT_REASON = "用户请求停止";

    private final AgentRunExecutionStore store;

    public AgentRunCancellationService(AgentRunExecutionStore store) {
        this.store = store;
    }

    public AgentRunExecutionView status(String agentId, String runId, String requester) {
        AgentRunExecutionEntity current = requireOwned(agentId, runId, requester);
        return AgentRunExecutionView.of(current);
    }

    public AgentRunExecutionView cancel(String agentId, String runId, String requester, String reason) {
        AgentRunExecutionEntity current = requireOwned(agentId, runId, requester);
        AgentRunExecutionStatus status = current.statusAsEnum();
        if (status.terminal() || status == AgentRunExecutionStatus.CANCEL_REQUESTED) {
            return AgentRunExecutionView.of(current);
        }

        long now = System.currentTimeMillis();
        String effectiveReason = reason == null || reason.isBlank() ? DEFAULT_REASON : reason.trim();
        boolean updated = store.requestCancel(current.getRunId(), requester, effectiveReason, now);
        AgentRunExecutionEntity refreshed = store.find(current.getRunId());
        if (refreshed == null) {
            throw AgentRunControlException.notFound(current.getRunId());
        }
        log.info("[RunExecution] 取消请求已记录 run={} user={} updated={} status={}",
                current.getRunId(), requester, updated, refreshed.getStatus());
        return AgentRunExecutionView.of(refreshed);
    }

    private AgentRunExecutionEntity requireOwned(String agentId, String runId, String requester) {
        if (runId == null || runId.isBlank()) {
            throw AgentRunControlException.notFound(runId);
        }
        AgentRunExecutionEntity current = store.find(runId.trim());
        if (current == null || agentId == null || !agentId.equals(current.getAgentName())) {
            throw AgentRunControlException.notFound(runId);
        }
        if (requester == null || requester.isBlank()
                || !requester.trim().equals(current.getUserId())) {
            throw AgentRunControlException.forbidden(runId);
        }
        return current;
    }
}

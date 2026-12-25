package com.md.agentplatform.server.chat;

import com.md.agentplatform.model.chat.response.ChatStreamEvent;
import com.md.agentplatform.model.runtime.entity.AgentRunExecutionEntity;
import com.md.agentplatform.model.runtime.model.AgentRunExecutionStatus;
import com.md.agentplatform.server.runtime.AgentRunExecutionStore;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/** 对话终态与执行状态表之间的幂等收口。 */
final class ChatExecutionReconciler {

    private static final Logger log = LoggerFactory.getLogger(ChatExecutionReconciler.class);

    private final AgentRunExecutionStore executionStore;

    ChatExecutionReconciler(AgentRunExecutionStore executionStore) {
        this.executionStore = executionStore;
    }

    String finalStatus(String runId, String current) {
        if (ChatStreamEvent.STATUS_WAITING.equals(current)) {
            return current;
        }
        return executionCancelled(runId) ? ChatStreamEvent.STATUS_CANCELLED : current;
    }

    boolean executionCancelled(String runId) {
        if (executionStore == null) {
            return false;
        }
        AgentRunExecutionEntity execution;
        try {
            execution = executionStore.find(runId);
        } catch (Exception error) {
            log.warn("[Chat] 读取执行状态失败 run={} err={}", runId, error.getMessage());
            return false;
        }
        if (execution == null) {
            return false;
        }
        AgentRunExecutionStatus status = execution.statusAsEnum();
        return status == AgentRunExecutionStatus.CANCEL_REQUESTED
                || status == AgentRunExecutionStatus.CANCELLED;
    }

    /**
     * 正常路径由 AgentRunCoordinator 收口；发出 done 前再做一次幂等兜底，
     * 防止 trace 已完成但执行表仍停在 RUNNING。
     */
    void reconcileTerminal(String runId, String status) {
        if (executionStore == null || ChatStreamEvent.STATUS_WAITING.equals(status)) {
            return;
        }
        try {
            AgentRunExecutionEntity row = executionStore.find(runId);
            if (row == null || row.terminal()) {
                return;
            }
            long now = System.currentTimeMillis();
            String owner = row.getOwnerInstance();
            if (ChatStreamEvent.STATUS_CANCELLED.equals(status)) {
                executionStore.markCancelled(runId, owner, now, "对话流取消收口");
            } else if (ChatStreamEvent.STATUS_ERROR.equals(status)) {
                executionStore.markFailed(runId, owner, now, "CHAT_STREAM_ERROR", "对话流异常结束");
            } else {
                executionStore.markDone(runId, owner, now);
            }
        } catch (RuntimeException error) {
            log.warn("[Chat] 兜底收口执行状态失败 run={} status={} err={}",
                    runId, status, error.toString());
        }
    }
}

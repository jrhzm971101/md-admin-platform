package com.md.agentplatform.server.runtime;

import com.md.agentplatform.model.runtime.entity.AgentRunExecutionEntity;
import com.md.agentplatform.model.runtime.model.AgentRunExecutionStatus;
import com.md.agentplatform.model.runtime.model.AgentRunSessionKey;
import org.junit.jupiter.api.Test;

import java.util.EnumSet;
import java.util.Map;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class AgentRunExecutionStateMachineTest {

    private static final long NOW = 1_800_000_000_000L;
    private static final long LEASE_UNTIL = NOW + 15_000L;

    @Test
    void startCreatesRunningLeaseAndStableSessionHash() {
        AgentRunExecutionEntity execution = running();

        assertEquals("t1-a1", execution.getRunId());
        assertEquals("agent-a", execution.getAgentName());
        assertEquals("user-a", execution.getUserId());
        assertEquals("session-a", execution.getSessionId());
        assertEquals(AgentRunExecutionStatus.RUNNING.name(), execution.getStatus());
        assertEquals(execution.getSessionHash(), execution.getActiveSessionKey());
        assertEquals(64, execution.getSessionHash().length());
        assertEquals("owner-a", execution.getOwnerInstance());
        assertEquals("rev-7", execution.getDefinitionRevision());
        assertEquals(NOW, execution.getStartedAtMs());
        assertEquals(NOW, execution.getHeartbeatAtMs());
        assertEquals(LEASE_UNTIL, execution.getLeaseExpiresAtMs());
        assertEquals(0L, execution.getVersion());
    }

    @Test
    void approvalCanPauseAndResumeWithoutReleasingSession() {
        AgentRunExecutionEntity execution = running();

        execution.waitForApproval(NOW + 1_000L);
        assertEquals(AgentRunExecutionStatus.WAITING_APPROVAL, execution.statusAsEnum());
        assertTrue(execution.statusAsEnum().occupiesSession());
        assertEquals(execution.getSessionHash(), execution.getActiveSessionKey());

        long resumedAt = NOW + 2_000L;
        execution.resume(resumedAt, resumedAt + 20_000L, "owner-b");
        assertEquals(AgentRunExecutionStatus.RUNNING, execution.statusAsEnum());
        assertEquals("owner-b", execution.getOwnerInstance());
        assertEquals(resumedAt, execution.getHeartbeatAtMs());
        assertEquals(resumedAt + 20_000L, execution.getLeaseExpiresAtMs());
    }

    @Test
    void cancellationMustPassThroughRequestedState() {
        AgentRunExecutionEntity execution = running();

        execution.requestCancel("user-a", "用户点击停止", NOW + 1_000L);
        assertEquals(AgentRunExecutionStatus.CANCEL_REQUESTED, execution.statusAsEnum());
        assertEquals(NOW + 1_000L, execution.getCancelRequestedAtMs());
        assertEquals("user-a", execution.getCancelRequestedBy());
        assertEquals("用户点击停止", execution.getStatusReason());
        assertTrue(execution.statusAsEnum().occupiesSession());

        execution.markCancelled(NOW + 2_000L, "执行线程已确认退出");
        assertEquals(AgentRunExecutionStatus.CANCELLED, execution.statusAsEnum());
        assertTrue(execution.terminal());
        assertEquals(NOW + 2_000L, execution.getEndedAtMs());
        assertNull(execution.getActiveSessionKey());
        assertNull(execution.getLeaseExpiresAtMs());
    }

    @Test
    void terminalStateClearsOnlyTheActiveSessionKey() {
        AgentRunExecutionEntity execution = running();
        String sessionHash = execution.getSessionHash();

        execution.markDone(NOW + 1_000L);

        assertEquals(AgentRunExecutionStatus.DONE, execution.statusAsEnum());
        assertNull(execution.getActiveSessionKey());
        assertEquals(sessionHash, execution.getSessionHash());
        assertEquals(NOW + 1_000L, execution.getEndedAtMs());
    }

    @Test
    void failedAndOrphanedCarryActionableDiagnostics() {
        AgentRunExecutionEntity failed = running();
        failed.markFailed(NOW + 1_000L, "MODEL_TIMEOUT", "模型调用超时");
        assertEquals(AgentRunExecutionStatus.FAILED, failed.statusAsEnum());
        assertEquals("MODEL_TIMEOUT", failed.getErrorCode());
        assertEquals("模型调用超时", failed.getErrorMessage());

        AgentRunExecutionEntity orphaned = running();
        orphaned.markOrphaned(NOW + 20_000L, "owner 租约过期");
        assertEquals(AgentRunExecutionStatus.ORPHANED, orphaned.statusAsEnum());
        assertEquals("owner 租约过期", orphaned.getStatusReason());
        assertNull(orphaned.getActiveSessionKey());
    }

    @Test
    void terminalStatesCannotRestartOrChangeAgain() {
        AgentRunExecutionEntity execution = running();
        execution.markDone(NOW + 1_000L);

        assertThrows(IllegalStateException.class,
                () -> execution.transitionTo(AgentRunExecutionStatus.RUNNING, NOW + 2_000L, null));
        assertThrows(IllegalStateException.class,
                () -> execution.requestCancel("user-a", "late", NOW + 2_000L));
        assertThrows(IllegalStateException.class,
                () -> execution.renewLease(NOW + 2_000L, NOW + 10_000L));
    }

    @Test
    void sameStateIsNotAStateTransition() {
        AgentRunExecutionEntity execution = running();

        assertFalse(AgentRunExecutionStatus.RUNNING.canTransitionTo(AgentRunExecutionStatus.RUNNING));
        assertThrows(IllegalStateException.class,
                () -> execution.transitionTo(AgentRunExecutionStatus.RUNNING, NOW + 1_000L, null));
    }

    @Test
    void approvalCannotJumpDirectlyToCancelled() {
        AgentRunExecutionEntity cancelledJump = running();
        cancelledJump.waitForApproval(NOW + 1_000L);
        assertThrows(IllegalStateException.class,
                () -> cancelledJump.markCancelled(NOW + 2_000L, "skip request"));
    }

    @Test
    void waitingApprovalCanBecomeOrphanedWhenOwnerDisappears() {
        AgentRunExecutionEntity execution = running();
        execution.waitForApproval(NOW + 1_000L);

        execution.markOrphaned(NOW + 2_000L, "owner 失联");

        assertEquals(AgentRunExecutionStatus.ORPHANED, execution.statusAsEnum());
    }

    @Test
    void transitionMatrixIsExplicitAndComplete() {
        Map<AgentRunExecutionStatus, Set<AgentRunExecutionStatus>> expected = Map.of(
                AgentRunExecutionStatus.RUNNING, EnumSet.of(
                        AgentRunExecutionStatus.WAITING_APPROVAL,
                        AgentRunExecutionStatus.CANCEL_REQUESTED,
                        AgentRunExecutionStatus.DONE,
                        AgentRunExecutionStatus.FAILED,
                        AgentRunExecutionStatus.ORPHANED),
                AgentRunExecutionStatus.WAITING_APPROVAL, EnumSet.of(
                        AgentRunExecutionStatus.RUNNING,
                        AgentRunExecutionStatus.CANCEL_REQUESTED,
                        AgentRunExecutionStatus.DONE,
                        AgentRunExecutionStatus.FAILED,
                        AgentRunExecutionStatus.ORPHANED),
                AgentRunExecutionStatus.CANCEL_REQUESTED, EnumSet.of(
                        AgentRunExecutionStatus.CANCELLED,
                        AgentRunExecutionStatus.DONE,
                        AgentRunExecutionStatus.FAILED),
                AgentRunExecutionStatus.DONE, Set.of(),
                AgentRunExecutionStatus.FAILED, Set.of(),
                AgentRunExecutionStatus.CANCELLED, Set.of(),
                AgentRunExecutionStatus.ORPHANED, Set.of());

        for (AgentRunExecutionStatus from : AgentRunExecutionStatus.values()) {
            Set<AgentRunExecutionStatus> allowed = expected.get(from);
            for (AgentRunExecutionStatus to : AgentRunExecutionStatus.values()) {
                assertEquals(allowed.contains(to), from.canTransitionTo(to),
                        "状态流转表与实现不一致: " + from + " -> " + to);
            }
        }
    }

    @Test
    void failedRequiresAtLeastOneDiagnostic() {
        AgentRunExecutionEntity execution = running();

        assertThrows(IllegalArgumentException.class,
                () -> execution.markFailed(NOW + 1_000L, " ", " "));
    }

    @Test
    void leaseExpiryIsEvaluatedOnlyForActiveExecutions() {
        AgentRunExecutionEntity execution = running();

        assertFalse(execution.isLeaseExpired(LEASE_UNTIL - 1));
        assertTrue(execution.isLeaseExpired(LEASE_UNTIL));
        execution.markDone(NOW + 1_000L);
        assertFalse(execution.isLeaseExpired(NOW + 1_000_000L));
    }

    @Test
    void sessionHashIsLengthPrefixedAndAvoidsConcatenationAmbiguity() {
        String first = AgentRunSessionKey.hash("ab", "c", "session");
        String second = AgentRunSessionKey.hash("a", "bc", "session");

        assertNotEquals(first, second);
        assertEquals(first, AgentRunSessionKey.hash("ab", "c", "session"));
    }

    @Test
    void startRejectsExpiredLeaseAndBlankIdentity() {
        assertThrows(IllegalArgumentException.class, () -> AgentRunExecutionEntity.start(
                "run", "agent", "user", "session", "owner", null, NOW, NOW));
        assertThrows(IllegalArgumentException.class, () -> AgentRunExecutionEntity.start(
                "run", "agent", "user", " ", "owner", null, NOW, LEASE_UNTIL));
    }

    private static AgentRunExecutionEntity running() {
        return AgentRunExecutionEntity.start(
                "t1-a1",
                "agent-a",
                "user-a",
                "session-a",
                "owner-a",
                "rev-7",
                NOW,
                LEASE_UNTIL);
    }
}

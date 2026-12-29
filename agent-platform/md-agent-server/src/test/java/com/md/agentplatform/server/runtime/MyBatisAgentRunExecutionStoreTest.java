package com.md.agentplatform.server.runtime;

import com.md.agentplatform.model.runtime.entity.AgentRunExecutionEntity;
import com.md.agentplatform.model.runtime.model.AgentRunExecutionStatus;
import org.junit.jupiter.api.Test;
import org.springframework.dao.DuplicateKeyException;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class MyBatisAgentRunExecutionStoreTest {

    private static final long NOW = 1_800_000_000_000L;

    @Test
    void expiredActiveRunIsReclaimedBeforeNewRunStarts() {
        AgentRunExecutionMapper mapper = mock(AgentRunExecutionMapper.class);
        MyBatisAgentRunExecutionStore store = new MyBatisAgentRunExecutionStore(mapper);
        AgentRunExecutionEntity candidate = candidate("new-run");
        AgentRunExecutionEntity stale = candidate("stale-run");
        stale.setLeaseExpiresAtMs(NOW - 1);

        when(mapper.insert(candidate))
                .thenThrow(new DuplicateKeyException("active session"))
                .thenReturn(1);
        when(mapper.findActiveBySessionKey(candidate.getActiveSessionKey())).thenReturn(stale);
        when(mapper.expireLease(
                eq(stale.getRunId()),
                eq(stale.getActiveSessionKey()),
                eq(AgentRunExecutionStatus.ORPHANED.name()),
                anyString(),
                eq(NOW))).thenReturn(1);

        AgentRunExecutionEntity acquired = store.acquire(candidate);

        assertEquals(candidate.getRunId(), acquired.getRunId());
        verify(mapper).expireLease(
                stale.getRunId(), stale.getActiveSessionKey(), AgentRunExecutionStatus.ORPHANED.name(),
                "owner 租约过期，执行被判定为遗留 run", NOW);
    }

    @Test
    void liveActiveRunRejectsSecondAcquireWithoutMutatingIt() {
        AgentRunExecutionMapper mapper = mock(AgentRunExecutionMapper.class);
        MyBatisAgentRunExecutionStore store = new MyBatisAgentRunExecutionStore(mapper);
        AgentRunExecutionEntity candidate = candidate("new-run");
        AgentRunExecutionEntity active = candidate("active-run");

        when(mapper.insert(candidate)).thenThrow(new DuplicateKeyException("active session"));
        when(mapper.findActiveBySessionKey(candidate.getActiveSessionKey())).thenReturn(active);

        RunAlreadyActiveException error =
                assertThrows(RunAlreadyActiveException.class, () -> store.acquire(candidate));

        assertEquals("active-run", error.activeRunId());
        assertEquals(AgentRunExecutionStatus.RUNNING.name(), error.activeStatus());
        assertTrue(error.getMessage().contains(RunAlreadyActiveException.CODE));
    }

    @Test
    void terminalTransitionUsesFreshVersionAndExplicitNullRelease() {
        AgentRunExecutionMapper mapper = mock(AgentRunExecutionMapper.class);
        MyBatisAgentRunExecutionStore store = new MyBatisAgentRunExecutionStore(mapper);
        AgentRunExecutionEntity active = candidate("run-1");
        active.setVersion(4L);

        when(mapper.selectById("run-1")).thenReturn(active);
        when(mapper.updateTransition(any(AgentRunExecutionEntity.class))).thenReturn(1);

        assertTrue(store.markDone("run-1", "owner", NOW + 100));
        assertEquals(AgentRunExecutionStatus.DONE.name(), active.getStatus());
        assertEquals(null, active.getActiveSessionKey());
        assertEquals(null, active.getLeaseExpiresAtMs());
        verify(mapper).updateTransition(active);
    }

    @Test
    void waitingApprovalExtendsLeaseAndApprovalResumesSameRowWithNewOwner() {
        AgentRunExecutionMapper mapper = mock(AgentRunExecutionMapper.class);
        MyBatisAgentRunExecutionStore store = new MyBatisAgentRunExecutionStore(mapper);
        AgentRunExecutionEntity active = candidate("run-wait");

        when(mapper.selectById("run-wait")).thenReturn(active);
        when(mapper.updateTransition(active)).thenReturn(1);
        assertTrue(store.waitForApproval(
                "run-wait", "owner", NOW + 1_000, NOW + 601_000));
        assertEquals(AgentRunExecutionStatus.WAITING_APPROVAL, active.statusAsEnum());
        assertEquals(NOW + 601_000, active.getLeaseExpiresAtMs());

        when(mapper.resumeWaiting(active)).thenReturn(1);
        AgentRunExecutionEntity resumed = store.resume(
                "run-wait", "new-owner", NOW + 2_000, NOW + 32_000);

        assertEquals("run-wait", resumed.getRunId());
        assertEquals(AgentRunExecutionStatus.RUNNING, resumed.statusAsEnum());
        assertEquals("new-owner", resumed.getOwnerInstance());
        assertEquals(NOW + 32_000, resumed.getLeaseExpiresAtMs());
        verify(mapper).resumeWaiting(active);
    }

    @Test
    void ownerMismatchAndLostOptimisticLockDoNotFinalize() {
        AgentRunExecutionMapper mapper = mock(AgentRunExecutionMapper.class);
        MyBatisAgentRunExecutionStore store = new MyBatisAgentRunExecutionStore(mapper);
        AgentRunExecutionEntity active = candidate("run-1");

        when(mapper.selectById("run-1")).thenReturn(active);
        assertFalse(store.markDone("run-1", "other-owner", NOW));

        active.setOwnerInstance("owner");
        when(mapper.updateTransition(active)).thenReturn(0);
        assertFalse(store.markDone("run-1", "owner", NOW));
    }

    @Test
    void lostLeaseRenewalReturnsFalse() {
        AgentRunExecutionMapper mapper = mock(AgentRunExecutionMapper.class);
        MyBatisAgentRunExecutionStore store = new MyBatisAgentRunExecutionStore(mapper);
        when(mapper.renewLease("run-1", "owner", NOW, NOW + 30_000)).thenReturn(0);

        assertFalse(store.renewLease("run-1", "owner", NOW, NOW + 30_000));
    }

    private static AgentRunExecutionEntity candidate(String runId) {
        return AgentRunExecutionEntity.start(
                runId,
                "agent",
                "user",
                "session",
                "owner",
                "rev-1",
                NOW,
                NOW + 30_000);
    }
}

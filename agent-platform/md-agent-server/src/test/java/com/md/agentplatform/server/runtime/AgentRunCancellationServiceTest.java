package com.md.agentplatform.server.runtime;

import com.md.agentplatform.model.runtime.entity.AgentRunExecutionEntity;
import com.md.agentplatform.model.runtime.model.AgentRunExecutionStatus;
import com.md.agentplatform.model.runtime.response.AgentRunExecutionView;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class AgentRunCancellationServiceTest {

    private static final long NOW = 1_800_000_000_000L;

    @Test
    void cancelPersistsRequestAndReturnsCancelRequestedView() {
        AgentRunExecutionStore store = mock(AgentRunExecutionStore.class);
        AgentRunExecutionEntity running = running();
        when(store.find("run-1")).thenReturn(running, cancelledRequestRow());
        when(store.requestCancel(anyString(), anyString(), anyString(), anyLong())).thenReturn(true);
        AgentRunCancellationService service = new AgentRunCancellationService(store);

        AgentRunExecutionView view = service.cancel("agent", "run-1", "user", "用户点击停止");

        assertEquals(AgentRunExecutionStatus.CANCEL_REQUESTED.name(), view.status());
        assertEquals(false, view.terminal());
        verify(store).requestCancel(
                eq("run-1"), eq("user"), eq("用户点击停止"), anyLong());
    }

    @Test
    void repeatedCancelIsIdempotent() {
        AgentRunExecutionStore store = mock(AgentRunExecutionStore.class);
        when(store.find("run-1")).thenReturn(cancelledRequestRow());
        AgentRunCancellationService service = new AgentRunCancellationService(store);

        AgentRunExecutionView view = service.cancel("agent", "run-1", "user", null);

        assertEquals(AgentRunExecutionStatus.CANCEL_REQUESTED.name(), view.status());
        verify(store, never()).requestCancel(anyString(), anyString(), anyString(), anyLong());
    }

    @Test
    void terminalRunReturnsCurrentStatusWithoutRewritingIt() {
        AgentRunExecutionStore store = mock(AgentRunExecutionStore.class);
        AgentRunExecutionEntity cancelled = running();
        cancelled.requestCancel("user", "stop", NOW);
        cancelled.markCancelled(NOW + 1, "执行方已确认退出");
        when(store.find("run-1")).thenReturn(cancelled);
        AgentRunCancellationService service = new AgentRunCancellationService(store);

        AgentRunExecutionView view = service.cancel("agent", "run-1", "user", null);

        assertEquals(AgentRunExecutionStatus.CANCELLED.name(), view.status());
        assertEquals(true, view.terminal());
        verify(store, never()).requestCancel(anyString(), anyString(), anyString(), anyLong());
    }

    @Test
    void wrongUserIsForbiddenAndWrongAgentIsNotFound() {
        AgentRunExecutionStore store = mock(AgentRunExecutionStore.class);
        when(store.find("run-1")).thenReturn(running());
        AgentRunCancellationService service = new AgentRunCancellationService(store);

        assertEquals(AgentRunControlException.Kind.FORBIDDEN,
                assertThrows(AgentRunControlException.class,
                        () -> service.cancel("agent", "run-1", "other", null)).kind());
        assertEquals(AgentRunControlException.Kind.NOT_FOUND,
                assertThrows(AgentRunControlException.class,
                        () -> service.cancel("other-agent", "run-1", "user", null)).kind());
    }

    private static AgentRunExecutionEntity running() {
        return AgentRunExecutionEntity.start(
                "run-1", "agent", "user", "session", "owner", null,
                NOW, NOW + 30_000);
    }

    private static AgentRunExecutionEntity cancelledRequestRow() {
        AgentRunExecutionEntity row = running();
        row.requestCancel("user", "用户点击停止", NOW + 100);
        return row;
    }
}

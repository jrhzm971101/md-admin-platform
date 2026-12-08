package com.md.agentplatform.controller.chat;

import com.md.agentplatform.model.runtime.model.AgentRunExecutionStatus;
import com.md.agentplatform.model.runtime.request.CancelRunRequest;
import com.md.agentplatform.model.runtime.response.AgentRunExecutionView;
import com.md.agentplatform.server.runtime.AgentRunCancellationService;
import com.md.agentplatform.server.runtime.AgentRunControlException;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class AgentRunControllerTest {

    @Test
    void cancelReturnsAcceptedAndStatusView() {
        AgentRunCancellationService service = mock(AgentRunCancellationService.class);
        when(service.cancel(eq("agent"), eq("run-1"), eq("console"), eq("用户点击停止")))
                .thenReturn(view(AgentRunExecutionStatus.CANCEL_REQUESTED, false));
        AgentRunController controller = new AgentRunController(service, null);

        ResponseEntity<?> response = controller.cancel(
                        "agent", "run-1", new CancelRunRequest("console", "用户点击停止"), null)
                .block();
        assertNotNull(response);

        assertEquals(HttpStatus.ACCEPTED, response.getStatusCode());
        AgentRunExecutionView body = assertInstanceOf(AgentRunExecutionView.class, response.getBody());
        assertEquals("run-1", body.runId());
        assertEquals("CANCEL_REQUESTED", body.status());
        assertEquals(false, body.terminal());
        assertEquals(true, body.cancellable());
    }

    @Test
    void statusReturnsCancelledTerminalView() {
        AgentRunCancellationService service = mock(AgentRunCancellationService.class);
        when(service.status("agent", "run-1", "console"))
                .thenReturn(view(AgentRunExecutionStatus.CANCELLED, true));
        AgentRunController controller = new AgentRunController(service, null);

        ResponseEntity<?> response = controller.status("agent", "run-1", null).block();
        assertNotNull(response);

        assertEquals(HttpStatus.OK, response.getStatusCode());
        AgentRunExecutionView body = assertInstanceOf(AgentRunExecutionView.class, response.getBody());
        assertEquals("CANCELLED", body.status());
        assertEquals(true, body.terminal());
        assertEquals(false, body.cancellable());
    }

    @Test
    void controlErrorsMapToForbidden() {
        AgentRunCancellationService service = mock(AgentRunCancellationService.class);
        when(service.cancel(anyString(), anyString(), anyString(), any()))
                .thenThrow(AgentRunControlException.forbidden("run-1"));
        AgentRunController controller = new AgentRunController(service, null);

        ResponseEntity<?> response = controller.cancel(
                        "agent", "run-1", new CancelRunRequest("console", null), null)
                .block();
        assertNotNull(response);

        assertEquals(HttpStatus.FORBIDDEN, response.getStatusCode());
    }

    private static AgentRunExecutionView view(AgentRunExecutionStatus status, boolean terminal) {
        return new AgentRunExecutionView(
                "run-1", "agent", "console", "session",
                status.name(), null, "owner", 1L, 2L, terminal, !terminal);
    }
}

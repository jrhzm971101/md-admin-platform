package com.md.agentplatform.model.trace.response;

import com.md.agentplatform.model.trace.model.AgentTraceRun;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;

class AgentRunStatusTest {

    @Test
    void mapsEveryTerminalOutcomeWithoutCollapsingCancellationIntoSuccess() {
        assertEquals("running", AgentRunStatus.wire(AgentTraceRun.STATUS_RUNNING));
        assertEquals("success", AgentRunStatus.wire(AgentTraceRun.STATUS_SUCCESS));
        assertEquals("failed", AgentRunStatus.wire(AgentTraceRun.STATUS_FAILED));
        assertEquals("cancelled", AgentRunStatus.wire(AgentTraceRun.STATUS_CANCELLED));
        assertEquals("timeout", AgentRunStatus.wire(AgentTraceRun.STATUS_TIMEOUT));
        assertEquals("rejected", AgentRunStatus.wire(AgentTraceRun.STATUS_REJECTED));
    }

    @Test
    void keepsLegacyHistoryReadable() {
        assertEquals("success", AgentRunStatus.wire("DONE"));
        assertEquals("failed", AgentRunStatus.wire("ERROR"));
        assertEquals(AgentRunEvent.STATUS_OK, AgentRunStatus.tone("DONE"));
        assertEquals(AgentRunEvent.STATUS_ERR, AgentRunStatus.tone("ERROR"));
    }

    @Test
    void cancellationUsesWaitToneAndFailuresUseErrorTone() {
        assertEquals(AgentRunEvent.STATUS_WAIT, AgentRunStatus.tone(AgentTraceRun.STATUS_CANCELLED));
        assertEquals(AgentRunEvent.STATUS_ERR, AgentRunStatus.tone(AgentTraceRun.STATUS_TIMEOUT));
        assertEquals(AgentRunEvent.STATUS_ERR, AgentRunStatus.tone(AgentTraceRun.STATUS_REJECTED));
    }
}

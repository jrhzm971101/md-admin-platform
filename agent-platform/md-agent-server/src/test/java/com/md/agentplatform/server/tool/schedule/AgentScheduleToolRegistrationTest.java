package com.md.agentplatform.server.tool.schedule;

import com.md.agentplatform.server.schedule.ScheduleAdminService;
import io.agentscope.core.tool.Toolkit;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.mockito.Mockito.mock;

class AgentScheduleToolRegistrationTest {

    @Test
    void annotationToolsRegisterWithoutLeakingContextAsLlmArgument() {
        Toolkit toolkit = new Toolkit();
        toolkit.registerTool(new AgentScheduleTool(mock(ScheduleAdminService.class)));

        assertNotNull(toolkit.getTool("agent-schedule-list"));
        assertNotNull(toolkit.getTool("agent-schedule-validate"));
        assertNotNull(toolkit.getTool("agent-schedule-create"));
        assertNotNull(toolkit.getTool("agent-schedule-control"));
        assertFalse(toolkit.getTool("agent-schedule-create")
                .getParameters().toString().contains("ScheduleToolContext"));
    }
}

package com.md.agentplatform.server.schedule;

import com.md.agentplatform.model.schedule.entity.AgentScheduleEntity;
import com.md.agentplatform.server.agent.AgentManager;
import com.md.agentplatform.server.config.PlatformRuntimeProperties;
import com.md.agentplatform.server.controlplane.store.ControlPlaneStore;
import com.md.agentplatform.server.runtime.AgentRunExecutionStore;
import com.md.agentplatform.server.schedule.store.ScheduleMapper;
import com.md.agentplatform.server.schedule.store.ScheduleRunMapper;
import org.junit.jupiter.api.Test;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.beans.factory.ObjectProvider;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;

class ScheduleExecutionServiceTest {

    @Test
    void skipPolicyTurnsOverlappingTriggerIntoVisibleSkippedRun() {
        ScheduleMapper schedules = mock(ScheduleMapper.class);
        ScheduleRunMapper runs = mock(ScheduleRunMapper.class);
        ScheduleExecutionService service = new ScheduleExecutionService(
                schedules,
                runs,
                mock(ObjectProvider.class),
                mock(ControlPlaneStore.class),
                mock(AgentRunExecutionStore.class),
                mock(QuartzScheduleBackend.class),
                new PlatformRuntimeProperties());
        doThrow(new DuplicateKeyException("active lock"))
                .doReturn(1)
                .when(runs).insert(any(com.md.agentplatform.model.schedule.entity.AgentScheduleRunEntity.class));

        AgentScheduleEntity schedule = new AgentScheduleEntity();
        schedule.setScheduleKey("sch-test");
        schedule.setAgentName("demo-agent");
        schedule.setConcurrencyPolicy("SKIP");

        var run = service.createRun(schedule, "SCHEDULED", 1L, "tester");

        assertEquals("SKIPPED", run.getStatus());
        assertEquals("OVERLAP", run.getErrorCode());
        assertNotNull(run.getStartedAtMs());
        verify(runs, times(2)).insert(
                any(com.md.agentplatform.model.schedule.entity.AgentScheduleRunEntity.class));
    }
}

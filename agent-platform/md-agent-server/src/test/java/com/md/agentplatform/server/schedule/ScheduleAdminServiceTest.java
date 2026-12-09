package com.md.agentplatform.server.schedule;

import com.md.agentplatform.model.agent.model.AgentDefinition;
import com.md.agentplatform.model.schedule.request.AgentScheduleUpsertRequest;
import com.md.agentplatform.server.agent.AgentDefinitionResolver;
import com.md.agentplatform.server.config.PlatformRuntimeProperties;
import com.md.agentplatform.server.controlplane.store.ControlPlaneStore;
import com.md.agentplatform.server.schedule.store.ScheduleMapper;
import com.md.agentplatform.server.schedule.store.ScheduleRunMapper;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class ScheduleAdminServiceTest {

    private final ScheduleMapper scheduleMapper = mock(ScheduleMapper.class);
    private final ScheduleRunMapper runMapper = mock(ScheduleRunMapper.class);
    private final QuartzScheduleBackend quartz = mock(QuartzScheduleBackend.class);
    private final AgentDefinitionResolver agentDefinitions = mock(AgentDefinitionResolver.class);
    private final ControlPlaneStore controlPlaneStore = mock(ControlPlaneStore.class);
    private final ScheduleExecutionService executionService = mock(ScheduleExecutionService.class);
    private ScheduleAdminService service;

    @BeforeEach
    void setUp() {
        service = new ScheduleAdminService(
                scheduleMapper, runMapper, quartz, agentDefinitions,
                controlPlaneStore, executionService, new PlatformRuntimeProperties());
        AgentDefinition definition = new AgentDefinition();
        definition.setName("demo-agent");
        when(agentDefinitions.resolve("demo-agent")).thenReturn(definition);
        when(quartz.nextFireTimesMs(any(), eq(5)))
                .thenReturn(List.of(1_800_000_000_000L, 1_800_086_400_000L));
    }

    @Test
    void validateReturnsNextFireTimesForValidCron() {
        var result = service.validate(validRequest("0 0 9 * * ?"), null);

        assertTrue(result.valid(), result.violations().toString());
        assertEquals(List.of(1_800_000_000_000L, 1_800_086_400_000L), result.nextFireTimesMs());
        assertEquals("Asia/Shanghai", result.normalizedZoneId());
    }

    @Test
    void validateRejectsInvalidCronAndMissingPrompt() {
        AgentScheduleUpsertRequest request = new AgentScheduleUpsertRequest(
                "日报", null, "demo-agent", null, null,
                "CRON", "bad-cron", null, null, 0L,
                "Asia/Shanghai", "DO_NOTHING", "SKIP", "SAME_DAY", 1_800_000L);

        var result = service.validate(request, null);

        assertFalse(result.valid());
        assertTrue(result.violations().stream().anyMatch(v -> v.contains("Cron")));
        assertTrue(result.violations().stream().anyMatch(v -> v.contains("promptKey")));
    }

    private static AgentScheduleUpsertRequest validRequest(String cron) {
        return new AgentScheduleUpsertRequest(
                "日报", "说明", "demo-agent", null, "生成日报",
                "CRON", cron, null, null, 0L,
                "Asia/Shanghai", "DO_NOTHING", "SKIP", "SAME_DAY", 1_800_000L);
    }
}

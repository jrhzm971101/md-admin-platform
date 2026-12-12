package com.md.agentplatform.server.analytics;

import com.md.agentplatform.server.analytics.entity.ModelCallFactEntity;
import com.md.agentplatform.server.analytics.mapper.AnalyticsMapper;
import com.md.agentplatform.server.analytics.mapper.AuditLogMapper;
import com.md.agentplatform.server.analytics.mapper.ToolUsageMapper;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.scheduling.concurrent.ThreadPoolTaskExecutor;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class AnalyticsTelemetryServiceTest {

    @Test
    void duplicateModelCallIdDoesNotIncrementMetricsTwice() {
        ThreadPoolTaskExecutor executor = mock(ThreadPoolTaskExecutor.class);
        AnalyticsMapper modelCalls = mock(AnalyticsMapper.class);
        ToolUsageMapper toolCalls = mock(ToolUsageMapper.class);
        AuditLogMapper audits = mock(AuditLogMapper.class);
        SimpleMeterRegistry registry = new SimpleMeterRegistry();
        when(modelCalls.insertIgnoreDuplicate(any())).thenReturn(1, 0);

        AnalyticsTelemetryService service = new AnalyticsTelemetryService(
                executor, modelCalls, toolCalls, audits, registry);
        ModelCallFactEntity fact = new ModelCallFactEntity();
        fact.setCallId("same-event-id");
        fact.setTotalTokens(150);

        service.recordModelCall(fact);
        service.recordModelCall(fact);

        ArgumentCaptor<Runnable> tasks = ArgumentCaptor.forClass(Runnable.class);
        verify(executor).execute(tasks.capture());
        tasks.getAllValues().forEach(Runnable::run);

        verify(modelCalls).insertIgnoreDuplicate(fact);
        assertThat(registry.get("agent.model.calls").counter().count()).isEqualTo(1);
        assertThat(registry.get("agent.model.tokens").counter().count()).isEqualTo(150);
    }
}

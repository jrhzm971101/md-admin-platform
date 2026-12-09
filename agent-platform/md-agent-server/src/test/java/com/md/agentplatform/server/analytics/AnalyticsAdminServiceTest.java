package com.md.agentplatform.server.analytics;

import com.md.agentplatform.model.analytics.response.AnalyticsViews;
import com.md.agentplatform.model.resource.entity.ModelEntity;
import com.md.agentplatform.server.analytics.entity.ModelQuotaEntity;
import com.md.agentplatform.server.analytics.mapper.AnalyticsMapper;
import com.md.agentplatform.server.analytics.mapper.ModelQuotaMapper;
import com.md.agentplatform.server.analytics.mapper.ToolUsageMapper;
import com.md.agentplatform.server.config.AnalyticsProperties;
import com.md.agentplatform.server.controlplane.store.mapper.ModelMapper;
import com.md.agentplatform.server.controlplane.store.mapper.AgentMapper;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class AnalyticsAdminServiceTest {

    @Test
    void dashboardUsesObservedCallsAndComputesModelCost() {
        AnalyticsMapper modelCalls = mock(AnalyticsMapper.class);
        ToolUsageMapper toolCalls = mock(ToolUsageMapper.class);
        ModelQuotaMapper quotaMapper = mock(ModelQuotaMapper.class);
        ModelMapper modelMapper = mock(ModelMapper.class);
        AgentMapper agentMapper = mock(AgentMapper.class);
        AnalyticsProperties properties = new AnalyticsProperties();

        AnalyticsRows.MetricRow summary = new AnalyticsRows.MetricRow();
        summary.setRequests(2);
        summary.setInputTokens(1_000_000);
        summary.setOutputTokens(500_000);
        summary.setCachedTokens(200_000);
        summary.setTotalTokens(1_500_000);
        summary.setErrors(1);
        summary.setActiveAgents(2);
        when(modelCalls.summary(anyLong(), anyLong(), any(), any(), any(), any(), any()))
                .thenReturn(summary);

        AnalyticsRows.SeriesRow point = new AnalyticsRows.SeriesRow();
        point.setBucketStartMs(1_800_000_000_000L);
        point.setRequests(2);
        point.setInputTokens(1_000_000);
        point.setOutputTokens(500_000);
        point.setTotalTokens(1_500_000);
        point.setErrors(1);
        when(modelCalls.series(anyLong(), anyLong(), anyLong(), any(), any(), any(), any(), any()))
                .thenReturn(List.of(point));

        AnalyticsRows.ModelRow modelUsage = new AnalyticsRows.ModelRow();
        modelUsage.setModelKey("model-a");
        modelUsage.setProvider("provider-a");
        modelUsage.setModelName("provider-model-a");
        modelUsage.setRequests(2);
        modelUsage.setInputTokens(1_000_000);
        modelUsage.setCachedTokens(200_000);
        modelUsage.setOutputTokens(500_000);
        modelUsage.setTotalTokens(1_500_000);
        modelUsage.setErrors(1);
        modelUsage.setAverageLatencyMs(120);
        when(modelCalls.byModel(anyLong(), anyLong(), any(), any(), any(), any(), any()))
                .thenReturn(List.of(modelUsage));
        when(modelCalls.byAgent(anyLong(), anyLong(), any(), any(), any(), any(), any()))
                .thenReturn(List.of());
        when(modelCalls.byUser(anyLong(), anyLong(), any(), any(), any(), any(), any()))
                .thenReturn(List.of());
        when(modelCalls.bySource(anyLong(), anyLong(), any(), any(), any(), any(), any()))
                .thenReturn(List.of());

        AnalyticsRows.MetricRow current = new AnalyticsRows.MetricRow();
        current.setRequests(12);
        current.setTotalTokens(5_000);
        when(modelCalls.currentWindow(
                anyLong(), anyLong(), any(), any(), any(), any(), any())).thenReturn(current);
        when(toolCalls.tools(anyLong(), anyLong(), any(), any())).thenReturn(List.of());
        when(toolCalls.resources(anyLong(), anyLong(), any())).thenReturn(List.of());

        ModelEntity model = new ModelEntity();
        model.setModelKey("model-a");
        model.setDisplayName("Model A");
        model.setProvider("provider-a");
        when(modelMapper.selectList(null)).thenReturn(List.of(model));
        when(agentMapper.selectList(null)).thenReturn(List.of());

        ModelQuotaEntity quota = new ModelQuotaEntity();
        quota.setModelKey("model-a");
        quota.setInputPricePerMillion(new BigDecimal("1"));
        quota.setOutputPricePerMillion(new BigDecimal("2"));
        quota.setCachedInputPricePerMillion(new BigDecimal("0.2"));
        quota.setCurrency("CNY");
        quota.setEnabled(true);
        when(quotaMapper.selectList(null)).thenReturn(List.of(quota));

        AnalyticsAdminService service = new AnalyticsAdminService(
                modelCalls, toolCalls, quotaMapper, modelMapper, agentMapper, properties);

        long now = System.currentTimeMillis();
        AnalyticsViews.Dashboard dashboard = service.dashboard(
                now - 3_600_000, now + 1, 5,
                null, null, null, null, null);

        assertThat(dashboard.summary().requests()).isEqualTo(2);
        assertThat(dashboard.summary().currentRpm()).isEqualTo(12);
        assertThat(dashboard.summary().currentTpm()).isEqualTo(5_000);
        assertThat(dashboard.summary().estimatedCost()).isEqualByComparingTo("1.8400");
        assertThat(dashboard.models()).singleElement()
                .satisfies(row -> {
                    assertThat(row.modelKey()).isEqualTo("model-a");
                    assertThat(row.estimatedCost()).isEqualByComparingTo("1.840000");
                });
    }
}

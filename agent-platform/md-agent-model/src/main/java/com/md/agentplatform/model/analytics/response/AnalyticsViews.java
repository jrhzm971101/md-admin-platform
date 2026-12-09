package com.md.agentplatform.model.analytics.response;

import java.math.BigDecimal;
import java.util.List;

/**
 * 运营统计、配额和审计接口的对外契约。
 *
 * <p>所有时间均为 epoch millis；页面不再自行推导 RPM、TPM 或成本口径。
 */
public final class AnalyticsViews {

    private AnalyticsViews() {
    }

    public record Period(
            long fromMs,
            long toMs,
            long bucketMs
    ) {
    }

    public record Summary(
            long requests,
            long inputTokens,
            long outputTokens,
            long cachedTokens,
            long totalTokens,
            long errors,
            double errorRate,
            long currentRpm,
            long currentTpm,
            long activeAgents,
            BigDecimal estimatedCost
    ) {
    }

    public record SeriesPoint(
            long bucketStartMs,
            long requests,
            long inputTokens,
            long outputTokens,
            long totalTokens,
            long errors
    ) {
    }

    public record ModelUsage(
            String modelKey,
            String displayName,
            String provider,
            long requests,
            long inputTokens,
            long outputTokens,
            long cachedTokens,
            long totalTokens,
            long errors,
            long averageLatencyMs,
            BigDecimal estimatedCost
    ) {
    }

    public record DimensionUsage(
            String key,
            String label,
            long requests,
            long totalTokens,
            long errors
    ) {
    }

    public record ToolUsage(
            String name,
            String category,
            String resourceName,
            long calls,
            long errors,
            long averageDurationMs,
            long lastCalledAtMs
    ) {
    }

    public record ResourceUsage(
            String resourceType,
            String agentName,
            String resourceName,
            long loads,
            long calls,
            long lastUsedAtMs
    ) {
    }

    public record QuotaView(
            String modelKey,
            String displayName,
            String provider,
            String quotaGroup,
            Long rpmLimit,
            Long tpmLimit,
            BigDecimal inputPricePerMillion,
            BigDecimal outputPricePerMillion,
            BigDecimal cachedInputPricePerMillion,
            String currency,
            Integer warningPercent,
            boolean enabled,
            long currentRpm,
            long currentTpm,
            long todayTokens,
            BigDecimal todayCost,
            String alertLevel
    ) {
    }

    public record Dashboard(
            Period period,
            Summary summary,
            List<SeriesPoint> series,
            List<ModelUsage> models,
            List<DimensionUsage> agents,
            List<DimensionUsage> users,
            List<DimensionUsage> sources,
            List<ToolUsage> tools,
            List<ResourceUsage> resources,
            List<QuotaView> quotas
    ) {
    }

    public record QuotaUpdate(
            String quotaGroup,
            Long rpmLimit,
            Long tpmLimit,
            BigDecimal inputPricePerMillion,
            BigDecimal outputPricePerMillion,
            BigDecimal cachedInputPricePerMillion,
            String currency,
            Integer warningPercent,
            Boolean enabled
    ) {
    }

    public record AuditEvent(
            String eventId,
            String requestId,
            String traceId,
            String actor,
            String resourceType,
            String resourceKey,
            String action,
            String httpMethod,
            String path,
            String status,
            Integer httpStatus,
            long durationMs,
            String clientIp,
            String detail,
            long occurredAtMs
    ) {
    }

    public record AuditPage(
            List<AuditEvent> items,
            long total,
            int page,
            int size
    ) {
    }
}

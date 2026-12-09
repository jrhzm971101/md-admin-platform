package com.md.agentplatform.server.analytics;

import com.md.agentplatform.model.analytics.response.AnalyticsViews;
import com.md.agentplatform.server.analytics.mapper.AuditLogMapper;
import org.springframework.stereotype.Service;

/** 审计查询。写入走 {@link AnalyticsTelemetryService} 的有界异步队列。 */
@Service
public class AuditAdminService {

    private final AuditLogMapper mapper;

    public AuditAdminService(AuditLogMapper mapper) {
        this.mapper = mapper;
    }

    public AnalyticsViews.AuditPage list(
            long fromMs,
            long toMs,
            String actor,
            String resourceType,
            String action,
            String status,
            int page,
            int size) {
        int safePage = Math.max(1, page);
        int safeSize = Math.max(1, Math.min(size, 200));
        long total = mapper.countPage(fromMs, toMs, blank(actor), blank(resourceType),
                blank(action), blank(status));
        return new AnalyticsViews.AuditPage(
                mapper.page(fromMs, toMs, blank(actor), blank(resourceType), blank(action),
                                blank(status), (safePage - 1) * safeSize, safeSize)
                        .stream()
                        .map(row -> new AnalyticsViews.AuditEvent(
                                row.getEventId(), row.getRequestId(), row.getTraceId(),
                                row.getActor(), row.getResourceType(), row.getResourceKey(),
                                row.getAction(), row.getHttpMethod(), row.getPath(),
                                row.getStatus(), row.getHttpStatus(), row.getDurationMs(),
                                row.getClientIp(), row.getDetail(), row.getOccurredAtMs()))
                        .toList(),
                total, safePage, safeSize);
    }

    private static String blank(String value) {
        return value == null || value.isBlank() ? null : value.trim();
    }
}

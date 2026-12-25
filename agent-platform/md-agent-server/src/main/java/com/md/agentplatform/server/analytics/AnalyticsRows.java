package com.md.agentplatform.server.analytics;

import lombok.Getter;
import lombok.Setter;

/** 分析查询的扁平投影，字段名与 Mapper SQL alias 一致。 */
public final class AnalyticsRows {

    private AnalyticsRows() {
    }

    @Getter
    @Setter
    public static class MetricRow {
        private long requests;
        private long inputTokens;
        private long outputTokens;
        private long cachedTokens;
        private long totalTokens;
        private long errors;
        private long activeAgents;
    }

    @Getter
    @Setter
    public static class SeriesRow {
        private long bucketStartMs;
        private long requests;
        private long inputTokens;
        private long outputTokens;
        private long totalTokens;
        private long errors;
    }

    @Getter
    @Setter
    public static class ModelRow {
        private String modelKey;
        private String provider;
        private String modelName;
        private long requests;
        private long inputTokens;
        private long outputTokens;
        private long cachedTokens;
        private long totalTokens;
        private long errors;
        private long averageLatencyMs;
    }

    @Getter
    @Setter
    public static class DimensionRow {
        private String dimensionKey;
        private long requests;
        private long totalTokens;
        private long errors;
    }

    @Getter
    @Setter
    public static class ToolRow {
        private String toolName;
        private String toolCategory;
        private String resourceName;
        private long calls;
        private long errors;
        private long averageDurationMs;
        private long lastCalledAtMs;
    }

    @Getter
    @Setter
    public static class ResourceRow {
        private String resourceType;
        private String agentName;
        private String resourceName;
        private long loads;
        private long calls;
        private long lastUsedAtMs;
    }

    /** 单条 run 内按 Agent / 工具聚合的真实调用次数，供执行链路实时补齐工具数。 */
    @Getter
    @Setter
    public static class RunToolRow {
        private String agentName;
        private String toolName;
        private long calls;
    }

    @Getter
    @Setter
    public static class AuditRow {
        private String eventId;
        private String requestId;
        private String traceId;
        private String actor;
        private String resourceType;
        private String resourceKey;
        private String action;
        private String httpMethod;
        private String path;
        private String status;
        private Integer httpStatus;
        private long durationMs;
        private String clientIp;
        private String detail;
        private long occurredAtMs;
    }
}

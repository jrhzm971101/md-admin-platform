package com.md.agentplatform.server.analytics;

import com.md.agentplatform.server.analytics.mapper.AnalyticsMapper;
import com.md.agentplatform.server.analytics.mapper.AuditLogMapper;
import com.md.agentplatform.server.analytics.mapper.ToolUsageMapper;
import com.md.agentplatform.server.config.AnalyticsProperties;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/** 运营明细与审计按配置保留期清理；汇总曲线直接在保留窗口内查询。 */
@Component
public class AnalyticsRetentionJob {

    private static final Logger log = LoggerFactory.getLogger(AnalyticsRetentionJob.class);
    private static final long DAY_MS = 86_400_000L;

    private final AnalyticsMapper modelCalls;
    private final ToolUsageMapper toolCalls;
    private final AuditLogMapper auditLogs;
    private final AnalyticsProperties properties;

    public AnalyticsRetentionJob(
            AnalyticsMapper modelCalls,
            ToolUsageMapper toolCalls,
            AuditLogMapper auditLogs,
            AnalyticsProperties properties) {
        this.modelCalls = modelCalls;
        this.toolCalls = toolCalls;
        this.auditLogs = auditLogs;
        this.properties = properties;
    }

    @Scheduled(cron = "0 25 3 * * *", zone = "Asia/Shanghai")
    public void clean() {
        long now = System.currentTimeMillis();
        int modelDeleted = modelCalls.deleteBefore(
                now - Math.max(1, properties.getModelFactRetentionDays()) * DAY_MS);
        int toolDeleted = toolCalls.deleteBefore(
                now - Math.max(1, properties.getToolFactRetentionDays()) * DAY_MS);
        int auditDeleted = auditLogs.deleteBefore(
                now - Math.max(1, properties.getAuditRetentionDays()) * DAY_MS);
        log.info("[Analytics] 保留期清理完成 model={} tool={} audit={}",
                modelDeleted, toolDeleted, auditDeleted);
    }
}

package com.md.agentplatform.server.config;

import lombok.Getter;
import lombok.Setter;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.stereotype.Component;

/** 运营分析与审计的容量、保留期配置。 */
@Getter
@Setter
@Component
@ConfigurationProperties(prefix = "agent-platform.analytics")
public class AnalyticsProperties {

    private int queueCapacity = 20_000;
    private int modelFactRetentionDays = 90;
    private int toolFactRetentionDays = 90;
    private int auditRetentionDays = 365;
    private int maxRangeDays = 90;
    private int minBucketMinutes = 1;
}

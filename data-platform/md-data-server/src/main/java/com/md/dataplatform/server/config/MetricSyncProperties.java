package com.md.dataplatform.server.config;

import com.md.dataplatform.model.metric.Grain;
import lombok.Data;
import org.springframework.boot.context.properties.ConfigurationProperties;

import java.time.Duration;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * 指标同步配置。
 *
 * <pre>
 * data-platform:
 *   metric-sync:
 *     enabled: true
 *     tick: 60s
 *     lookback-days: 90
 *     fetch-limit: 5000
 *     grains:
 *       REALTIME: { interval: 1m,  stale-after: 5m }
 *       HOURLY:   { interval: 5m,  stale-after: 3h }
 *       DAILY:    { interval: 15m, stale-after: 26h }
 *     regions:
 *       MTN-Uganda: { magic-url: "...", data-source: doris_ug, tz: Africa/Kampala }
 * </pre>
 *
 * <p>关键设计：**同步频率由"数据变化有多快"决定，不由告警评估周期决定**。
 * 一条 P0 规则可能 15 分钟评估一次，但它引用的 DAILY 指标 15 分钟内根本不变，
 * 因此不需要 15 分钟同步一次 —— 按粒度分级才是对的。
 */
@Data
@ConfigurationProperties(prefix = "data-platform.metric-sync")
public class MetricSyncProperties {

    /** 总开关。默认关：本地开发与单元测试不应该去打远端。 */
    private boolean enabled = false;

    /** 调度心跳间隔。每次心跳只做"该跑谁"的判断，实际拉取按各粒度的 interval 决定。 */
    private Duration tick = Duration.ofSeconds(60);

    /**
     * 回看窗口（天）。两条用途：
     * ① 增量拉取时做分区裁剪，避免全表扫；
     * ② 首次同步（游标为空）时的初始窗口。
     */
    private int lookbackDays = 90;

    /** 单次 Magic API 拉取的行数上限。实际会请求 limit+1 用于检测截断。 */
    private int fetchLimit = 5000;

    /** 链路②单次从 MySQL 取变更行的上限。 */
    private int esSyncLimit = 2000;

    private Http http = new Http();

    /** 粒度 → 策略。key 用 {@link Grain#name()}（大写），缺项时启动即失败，不给默认值兜底。 */
    private Map<String, GrainPolicy> grains = new LinkedHashMap<>();

    /** 站点 → 远端接入信息。 */
    private Map<String, Region> regions = new LinkedHashMap<>();

    private Es es = new Es();

    /** 取某粒度的策略；未配置则抛异常（**不兜底**，否则配置漏写会静默用错频率）。 */
    public GrainPolicy policyFor(Grain grain) {
        GrainPolicy policy = grains.get(grain.name());
        if (policy == null) {
            throw new IllegalStateException(
                    "data-platform.metric-sync.grains 缺少粒度配置: " + grain.name()
                            + "，已配置: " + grains.keySet());
        }
        return policy;
    }

    @Data
    public static class GrainPolicy {
        /** 拉取间隔。 */
        private Duration interval = Duration.ofMinutes(15);

        /**
         * 新鲜度阈值：本地该粒度最近一次成功同步距今超过它，就认为数据"变旧"。
         *
         * <p>变旧的处理是**跳过评估 + 发运维通知**，而不是拿旧值当新值比阈值。
         */
        private Duration staleAfter = Duration.ofHours(26);
    }

    @Data
    public static class Http {
        private Duration connectTimeout = Duration.ofSeconds(5);

        /**
         * 读超时。**必须显式设置**：无超时的 HTTP 客户端在网络半挂时会把同步线程静默占住，
         * 表现是"同步不再推进、也没有任何报错"。
         */
        private Duration readTimeout = Duration.ofSeconds(30);
    }

    @Data
    public static class Region {
        /** Magic API 执行 SQL 的地址（每个区域一个）。 */
        private String magicUrl;

        /** Magic API 中注册的数据源名，如 {@code doris_ug}。 */
        private String dataSource;

        /** 区域时区，如 {@code Africa/Kampala}。决定 UTC 换算与"业务日"的边界。 */
        private String tz;

        private boolean enabled = true;
    }

    @Data
    public static class Es {
        /** 链路②开关。关掉只影响报表，**不影响告警**。 */
        private boolean enabled = false;

        private String baseUrl = "http://127.0.0.1:9200";

        private String username = "";

        private String password = "";

        /** 索引名前缀，实际索引为 {@code <prefix>-yyyyMMdd}。 */
        private String indexPrefix = "metric_fact";
    }
}

package com.md.dataplatform.model.metric;

import lombok.Data;

import java.io.Serializable;
import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.LocalDateTime;

/**
 * 指标取值事实行（{@code md-data-platform.metric_fact}）。
 *
 * <p>字段分组与 {@code docs/data/db/metric_fact_field_mapping.md} 一一对应：
 * A 业务键与维度 / B 取值 / C 溯源 / D 本地时区附加 / E 字典冗余 / F 审计。
 *
 * <p>不做业务转换：本类的数值字段与 Doris 契约表是**同一个数**（比率存百分数，98.5 表示 98.5%）。
 */
@Data
public class MetricFactRow implements Serializable {

    // ── A 组：业务键与维度 ──

    /** 业务日（区域本地日历日），对应 DDL 的 DATE 列。不是"时间点"，不要往里塞时刻。 */
    private LocalDate statDate;
    private String projectCode;
    private String metricCode;
    private Grain grain;
    private LocalDateTime statTime;
    private String dimChannel;
    private String dimCustomerSegment;

    // ── B 组：取值（互斥，按 valueType 二选一） ──

    private BigDecimal valueNum;
    private String valueCode;
    private BigDecimal numerator;
    private BigDecimal denominator;

    // ── C 组：溯源 ──

    private String etlBatchId;
    private String calcVersion;
    private LocalDateTime etlTime;

    // ── D 组：本地附加（跨区域可比较性） ──

    private LocalDateTime statTimeUtc;
    private LocalDateTime etlTimeUtc;
    private String projectTz;

    // ── E 组：字典冗余（同步时从 metric_def 展开） ──

    private String metricName;
    private String domainCode;
    private String valueType;
    private String aggType;
    private String unit;
    private Integer scale;

    // ── F 组：审计。写入时不由应用赋值（走 DDL 的 DEFAULT / ON UPDATE），
    //    读取时回填，用于链路②的增量游标（updated_at）。

    private LocalDateTime createdAt;
    private LocalDateTime updatedAt;

    /**
     * 业务键，用于日志定位与 ES 文档 _id。
     *
     * <p>与 DDL 的 {@code uk_metric_fact} 七列严格一致；ES 侧拿它当 {@code _id}，
     * 于是重复复制同一行是覆盖而非新增，链路②天然幂等。
     */
    public String businessKey() {
        return String.join("|",
                String.valueOf(statDate),
                projectCode,
                metricCode,
                String.valueOf(grain),
                String.valueOf(statTime),
                dimChannel,
                dimCustomerSegment);
    }
}

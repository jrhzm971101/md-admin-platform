package com.md.dataplatform.server.repository;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.LocalDateTime;

/**
 * 走势序列的原始行：某指标某一天里的一条未下钻记录。
 *
 * <p>取原始行而不是让 SQL 直接 GROUP BY，是因为逐日聚合规则取决于 agg_type
 * （比率型要回到分子分母重算，不能对百分比求平均），把规则放 Java 里才测得动。
 *
 * @param statDate    业务日
 * @param statTime    取值时点
 * @param valueNum    数值型取值
 * @param numerator   比率型分子；非比率型为 null
 * @param denominator 比率型分母；非比率型为 null
 */
public record MetricSeriesRow(LocalDate statDate,
                              LocalDateTime statTime,
                              BigDecimal valueNum,
                              BigDecimal numerator,
                              BigDecimal denominator) {
}

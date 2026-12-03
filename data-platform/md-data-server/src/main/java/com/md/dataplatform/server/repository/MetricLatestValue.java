package com.md.dataplatform.server.repository;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.LocalDateTime;

/**
 * 某指标在权威层的最新取值。
 *
 * <p>只认未下钻行（dim_channel=ALL 且 dim_customer_segment=ALL）：维度下钻行的值是子集口径，
 * 拿它当整体值会让页面上的「当前值」随最后写入的维度随机变化 —— 看着正常，数字却是错的。
 *
 * @param metricCode  指标编码
 * @param statDate    取值所属业务日（区域本地日历日）
 * @param statTime    取值时点（区域本地墙上时间）
 * @param statTimeUtc 取值时点的 UTC 换算。**新鲜度判断只能用它**：stat_time 是区域本地时间，
 *                    拿去和服务器时间比大小等于跨时区做减法，Uganda(UTC+3) 会凭空多出 3 小时
 * @param valueNum    数值型取值；状态型为 null
 * @param valueCode   状态型取值；数值型为 null
 */
public record MetricLatestValue(String metricCode,
                                LocalDate statDate,
                                LocalDateTime statTime,
                                LocalDateTime statTimeUtc,
                                BigDecimal valueNum,
                                String valueCode) {
}

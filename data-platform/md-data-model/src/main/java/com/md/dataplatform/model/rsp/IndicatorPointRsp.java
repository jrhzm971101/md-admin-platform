package com.md.dataplatform.model.rsp;

import java.math.BigDecimal;

/**
 * 走势图上的一个点。
 *
 * <p>at 用业务日（yyyy-MM-dd）而不是时间戳：告警与报表都按业务日对齐，
 * 给前端 UTC 时刻会引入一次时区换算，而那次换算正是跨区域指标最容易错的地方。
 *
 * @param at    业务日
 * @param value 该业务日的取值（未下钻口径）
 */
public record IndicatorPointRsp(String at, BigDecimal value) {
}

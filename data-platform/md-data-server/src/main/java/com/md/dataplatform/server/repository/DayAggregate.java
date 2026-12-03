package com.md.dataplatform.server.repository;

import java.time.LocalDate;
import java.time.LocalDateTime;

/**
 * 本地事实表的按日汇总，供到齐闸门使用。
 *
 * @param statDate     业务日
 * @param localCnt     本地 DISTINCT metric_code 数
 * @param localDimRows 本地总行数（含维度下钻）
 * @param maxEtlTime   本地该日 MAX(etl_time)，新鲜度的判断依据
 */
public record DayAggregate(LocalDate statDate, int localCnt, int localDimRows, LocalDateTime maxEtlTime) {
}

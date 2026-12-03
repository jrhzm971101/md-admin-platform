package com.md.dataplatform.server.service;

import com.md.dataplatform.model.metric.Grain;
import com.md.dataplatform.model.metric.MetricDayCoverage;

import java.time.LocalDate;
import java.util.List;

/**
 * 按日到齐闸门：镜像上游批次状态 + 核对本地行数，产出"这天能不能参与评估"的结论。
 */
public interface MetricCoverageService {

    /**
     * 重算 [今天-lookbackDays, 今天] 区间的到齐状态。
     *
     * @param truncatedDay 本次拉取中被判定为真截断的业务日（可为 null）；该天会被标记为不可评估
     */
    void refresh(String projectCode, Grain grain, LocalDate truncatedDay);

    /** 查询某天的闸门结论。告警评估**必须先问它**，不要直接查事实表。 */
    MetricDayCoverage require(String projectCode, Grain grain, LocalDate statDate);

    /** 区间查询，供运维端点与报表使用。 */
    List<MetricDayCoverage> list(String projectCode, Grain grain, LocalDate from, LocalDate to);
}

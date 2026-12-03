package com.md.dataplatform.server.repository;

import java.time.LocalDate;

/**
 * Doris ads.metric_etl_batch 的一行 —— 上游自报的批次到齐状态。
 *
 * <p>它是 metric_day_coverage 里 expected_cnt / loaded_cnt / upstream_status 的来源。
 * **必须本地镜像**：告警评估是高频路径，不能为了看一眼"到齐没"就去请求远端。
 *
 * @param statDate 业务日
 * @param grain    粒度
 * @param batchId  批次号
 * @param status   RUNNING / SUCCESS / FAILED / PARTIAL
 * @param expected 应有指标数
 * @param loaded   实际写入指标数
 */
public record UpstreamBatchRow(LocalDate statDate,
                               String grain,
                               String batchId,
                               String status,
                               Integer expected,
                               Integer loaded) {
}

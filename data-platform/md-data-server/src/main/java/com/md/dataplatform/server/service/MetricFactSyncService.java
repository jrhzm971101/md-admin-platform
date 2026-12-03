package com.md.dataplatform.server.service;

import com.md.dataplatform.model.metric.Grain;
import com.md.dataplatform.model.metric.SyncOutcome;

import java.time.LocalDate;

/**
 * 链路①：区域 Doris → 本地 MySQL 权威层。
 */
public interface MetricFactSyncService {

    /**
     * 增量同步一个 (站点, 粒度)：按 {@code etl_time} 水位拉取变更行并 upsert。
     *
     * <p>失败或探测到截断时**不推进水位**，因此下一轮会从同一位置重来。
     */
    SyncOutcome syncIncremental(String projectCode, Grain grain);

    /**
     * 按天重建：从远端取该业务日的**整天快照**，本地事务内「删除 + 插入」。
     *
     * <p>与增量路径语义不同（见 {@code MetricFactRepository} 的类注释）。
     * 用于首次装载、口径变更、修复，以及人工对账。
     */
    SyncOutcome rebuildDay(String projectCode, Grain grain, LocalDate statDate);
}

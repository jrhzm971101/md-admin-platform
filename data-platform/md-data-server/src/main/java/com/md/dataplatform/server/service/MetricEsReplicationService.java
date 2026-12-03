package com.md.dataplatform.server.service;

import com.md.dataplatform.model.metric.Grain;
import com.md.dataplatform.model.metric.SyncOutcome;

/**
 * 链路②：本地 MySQL 权威层 → 本地 ES 派生层。
 *
 * <p>刻意做成单向复制：ES 只是"更好查的一份拷贝"，随时可以从 MySQL 重灌。
 * 因此链路②失败**不影响告警**，只影响报表。
 */
public interface MetricEsReplicationService {

    /** 增量复制一个 (站点, 粒度)：按 {@code updated_at} 水位搬运变更行。 */
    SyncOutcome replicate(String projectCode, Grain grain);
}

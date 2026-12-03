package com.md.dataplatform.model.metric;

import com.baomidou.mybatisplus.annotation.TableField;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

import java.io.Serializable;
import java.time.LocalDate;
import java.time.LocalDateTime;

/**
 * 指标按日到齐状态（{@code md-data-platform.metric_day_coverage}）—— 告警评估的前置闸门。
 *
 * <p>铁律：**取不到数 ≠ 值是 0**。{@code isReady=false} 时必须"跳过该指标组评估 + 发运维通知"，
 * 绝不能按缺失值去比阈值（{@code 0 < 90%} 会立刻打出一堆假 P0）。
 *
 * <p>主键是 {@code (project_code, grain, stat_date)} 复合键，读写走显式 SQL
 * （{@code MetricDayCoverageMapper}），不用 {@code BaseMapper}。
 */
@Data
@TableName("metric_day_coverage")
public class MetricDayCoverage implements Serializable {

    /** 未就绪原因：上游自己报失败。 */
    public static final String REASON_UPSTREAM_FAILED = "UPSTREAM_FAILED";
    /** 未就绪原因：上游还在跑 / 还没登记。 */
    public static final String REASON_UPSTREAM_PENDING = "UPSTREAM_PENDING";
    /** 未就绪原因：上游说齐了，我们却没拉全（截断/漏指标的经典信号）。 */
    public static final String REASON_COUNT_SHORT = "COUNT_SHORT";
    /** 未就绪原因：本地一行都没有。 */
    public static final String REASON_NOT_YET_LOADED = "NOT_YET_LOADED";
    /** 未就绪原因：拉取触达 LIMIT 上限，数据可能被截断。 */
    public static final String REASON_TRUNCATED = "TRUNCATED";

    private String projectCode;
    private Grain grain;
    /** 业务日（区域本地日历日）。 */
    private LocalDate statDate;

    /** 镜像自 Doris {@code metric_etl_batch.expected_metric_cnt}。 */
    private Integer expectedCnt;
    /** 镜像自 Doris {@code metric_etl_batch.loaded_metric_cnt}。 */
    private Integer loadedCnt;
    /** 本地 {@code COUNT(DISTINCT metric_code)}。 */
    private Integer localCnt;
    /** 本地总行数（含维度下钻）。 */
    private Integer localDimRows;
    /** 镜像自 Doris {@code metric_etl_batch.status}。 */
    private String upstreamStatus;
    private String upstreamBatchId;
    private LocalDateTime maxEtlTime;
    /** 本次拉取是否触达 LIMIT 上限。 */
    private boolean fetchTruncated;

    /** 列名是 {@code is_ready}；不标注的话它不会被映射，闸门会永远读到 false —— 那等于告警静默停摆。 */
    @TableField("is_ready")
    private boolean ready;
    private String notReadyReason;
    private LocalDateTime checkedAt;

    /**
     * 重算闸门结论。是纯函数，读时 O(1)，不存在"状态字段漂移"。
     *
     * <p>顺序刻意如此：先判"有没有数据"，再判"齐不齐"，最后判"有没有被截断"——
     * 报出来的原因要指向**可操作的下一步**（是催上游、还是查我们自己的拉取）。
     */
    public void recompute() {
        this.checkedAt = LocalDateTime.now();

        if (fetchTruncated) {
            this.ready = false;
            this.notReadyReason = REASON_TRUNCATED;
            return;
        }
        if (localCnt == null || localCnt == 0) {
            this.ready = false;
            this.notReadyReason = REASON_NOT_YET_LOADED;
            return;
        }
        if (upstreamStatus == null || !"SUCCESS".equalsIgnoreCase(upstreamStatus.trim())) {
            this.ready = false;
            this.notReadyReason = isFailedStatus(upstreamStatus) ? REASON_UPSTREAM_FAILED : REASON_UPSTREAM_PENDING;
            return;
        }
        if (expectedCnt != null && localCnt < expectedCnt) {
            this.ready = false;
            this.notReadyReason = REASON_COUNT_SHORT;
            return;
        }
        this.ready = true;
        this.notReadyReason = null;
    }

    private static boolean isFailedStatus(String status) {
        if (status == null) {
            return false;
        }
        String normalized = status.trim().toUpperCase(java.util.Locale.ROOT);
        return "FAILED".equals(normalized) || "PARTIAL".equals(normalized);
    }
}

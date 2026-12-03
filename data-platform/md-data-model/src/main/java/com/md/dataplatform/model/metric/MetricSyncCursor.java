package com.md.dataplatform.model.metric;

import com.baomidou.mybatisplus.annotation.TableField;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

import java.io.Serializable;
import java.time.LocalDateTime;

/**
 * 同步游标（{@code md-data-platform.metric_sync_cursor}），主键 = 区域 × 粒度 × 链路。
 *
 * <p>{@link #cursorTime} 是**源侧变更时间的高水位**：
 * 链路①取 Doris 的 {@code etl_time}；链路②取本库的 {@code updated_at}。
 *
 * <p>刻意的选择：不用 {@code stat_date} 当游标。上游补数（重算 90 天前的数据）时
 * {@code stat_date} 是旧的而 {@code etl_time} 是新的，只有后者能捕获补数。
 *
 * <p>主键是 {@code (project_code, grain, target_code)} 复合键，没有单列代理主键，
 * 因此读写一律走显式 SQL（{@code MetricSyncCursorMapper} 的 upsert / select），
 * 不用 {@code BaseMapper} 那套「按 id 增删改查」。
 */
@Data
@TableName("metric_sync_cursor")
public class MetricSyncCursor implements Serializable {

    private String projectCode;
    private Grain grain;

    /** 列名是 {@code target_code}，不是 {@code target}，所以必须显式标注。 */
    @TableField("target_code")
    private SyncTarget target;
    private LocalDateTime cursorTime;
    private String lastBatchId;
    private String lastStatus;
    private Integer lastRowCount;
    private Integer consecutiveFailures;
    private LocalDateTime lastStartedAt;
    private LocalDateTime lastFinishedAt;
    private String lastError;

    /** 拉起一次同步（尚未结束时）。 */
    public void markStarted(String batchId, LocalDateTime startedAt) {
        this.lastBatchId = batchId;
        this.lastStartedAt = startedAt;
        this.lastStatus = "RUNNING";
        this.lastError = null;
    }

    /** 成功收尾：推进水位，清零失败计数。 */
    public void markSuccess(LocalDateTime newCursor, int rowCount, LocalDateTime finishedAt) {
        if (newCursor != null && (this.cursorTime == null || newCursor.isAfter(this.cursorTime))) {
            this.cursorTime = newCursor;
        }
        this.lastStatus = "SUCCESS";
        this.lastRowCount = rowCount;
        this.consecutiveFailures = 0;
        this.lastFinishedAt = finishedAt;
        this.lastError = null;
    }

    /**
     * 失败收尾：**绝不推进水位**。
     *
     * <p>失败时推进水位是同类系统最经典的数据丢失来源 —— 一旦推进，
     * 这一批没拉到的行就永远不会被再拉一次。
     */
    public void markFailed(String status, String error, LocalDateTime finishedAt) {
        this.lastStatus = status;
        this.consecutiveFailures = (this.consecutiveFailures == null ? 0 : this.consecutiveFailures) + 1;
        this.lastFinishedAt = finishedAt;
        this.lastError = error == null ? null : (error.length() > 512 ? error.substring(0, 512) : error);
    }
}

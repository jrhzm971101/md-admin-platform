package com.md.dataplatform.model.metric;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

import java.io.Serializable;
import java.time.LocalDateTime;

/**
 * 指标自检日志（{@code md-data-platform.metric_check_log}）—— 详情抽屉「立即自检」的结果。
 *
 * <p>一次自检插一行，页面取最新一行。**不更新旧行**：自检历史本身就是"链路抖没抖"的证据。
 * {@code projectCode} 是写时的站点快照 —— 指标换了站点后仍能追溯当时查的是哪个区域。
 *
 * <p>表里没有 {@code created_at}/{@code updated_at}，只有业务语义的 {@code checkedAt}，
 * 因此不继承 {@code BaseEntity}。
 */
@Data
@TableName("metric_check_log")
public class MetricCheckLog implements Serializable {

    /** 主键，数据库自增。 */
    @TableId(value = "id", type = IdType.AUTO)
    private Long id;

    /** 被检查的指标 {@code metric_def.id}。 */
    private Long metricId;

    /** 站点快照。 */
    private String projectCode;

    /** 检查来源：LOCAL_CHAIN（本地权威层）/ REMOTE_PROBE（远端探活，尚未实现）。 */
    private CheckSource source;

    /** 是否通过。 */
    private Boolean ok;

    /** 结论说明。失败时必须写清卡在哪一步，不许只写「失败」。 */
    private String note;

    /** 自检耗时（毫秒）。 */
    private Integer costMs;

    /** 触发人（JWT 登录名）；空=系统或调度触发。 */
    private String checkedBy;

    /** 自检时刻。 */
    private LocalDateTime checkedAt;
}

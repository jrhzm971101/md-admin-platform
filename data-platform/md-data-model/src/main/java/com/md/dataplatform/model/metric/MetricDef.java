package com.md.dataplatform.model.metric;

import com.baomidou.mybatisplus.annotation.TableName;
import com.baomidou.mybatisplus.annotation.FieldStrategy;
import com.baomidou.mybatisplus.annotation.TableField;
import com.md.dataplatform.model.base.BaseEntity;
import lombok.Data;
import lombok.EqualsAndHashCode;

/**
 * 指标字典（{@code md-data-platform.metric_def}）—— 指标的口径与元数据，页面「指标字典库」的落库形态。
 *
 * <p>字段名与 DDL 逐列对应（下划线转驼峰由 MyBatis 配置负责），枚举列的取值就是枚举的 {@code name()}。
 *
 * <p><b>只读的列</b>：{@code domainCode}。领域归属由业务确认后直接在库里维护
 * （见 {@code docs/data/db/md_data.sql} 头部 [4]），平台读它（同步链路要把它展开进事实表的冗余列），
 * 但插入与更新都写不到它 —— 见该字段上的策略说明。
 *
 * <p>与 {@link MetricFactRow} 之类事实行的区别：本类是**平台自己维护的元数据**，
 * 只在 MySQL 存在，不进 Doris、不进 ES。
 *
 * <p><b>字段级写入策略</b>（MyBatis-Plus 默认「null 字段不出现在 SQL 里」，这里只对例外打标注）：
 * <ul>
 *   <li>{@code NEVER} —— 这三列任何更新都不许带：{@code metricCode}（跨团队契约键，改了等于换一条指标）、
 *       {@code projectCode}（跨站点搬指标属于迁移，不是编辑）、{@code sqlText}（大数据团队维护，平台只读）。</li>
 *   <li>{@code ALWAYS} —— 允许用户清空的列。默认策略下「把说明清空」会变成「保持原值」，
 *       页面看起来像保存没生效；这两列因此必须显式写 null。</li>
 * </ul>
 */
@Data
@EqualsAndHashCode(callSuper = true)
@TableName("metric_def")
public class MetricDef extends BaseEntity {

    /** 站点：MTN-Uganda / MTN-Ghana。 */
    @TableField(updateStrategy = FieldStrategy.NEVER)
    private String projectCode;

    /** 指标编码。跨团队契约键，由 {@code srcSqlPath} 的文件名推导，落库后不允许再改。 */
    @TableField(updateStrategy = FieldStrategy.NEVER)
    private String metricCode;

    /** 中文名，可改，仅展示。 */
    private String metricName;

    /** 口径说明。 */
    @TableField(updateStrategy = FieldStrategy.ALWAYS)
    private String metricDesc;

    /** 页面「类型」分类：NUMERIC / STATE / STATISTICAL。 */
    private IndicatorKind indicatorKind;

    /**
     * 领域归属（funnel/payment/risk/...）。
     *
     * <p><b>平台只读</b>：insert / update 两条策略都是 {@code NEVER}，也就是这一列永远不会出现在
     * MyBatis-Plus 生成的 INSERT / UPDATE 语句里。领域归属还没由业务定下来，
     * 平台既不猜也不覆盖；写死在这里的用意是让「页面保存一次把别人填好的领域清空」
     * 在编译期就不可能发生，而不是指望每个调用点都记得别动它。
     * 同步链路读它，是为了把领域展开进事实表的冗余列（报表分组要用）。
     */
    @TableField(insertStrategy = FieldStrategy.NEVER, updateStrategy = FieldStrategy.NEVER)
    private String domainCode;

    /** 值形态：NUMBER / STATE。由 {@code indicatorKind} 推导，不与页面独立填。 */
    private MetricValueType valueType;

    /** 聚合语义：SUM / COUNT / RATIO / AVG / LAST / MAX。 */
    private MetricAggType aggType;

    /** 粒度：REALTIME / HOURLY / DAILY。 */
    private Grain grain;

    /** 调度频率文案（展示用，非机器格式）。 */
    private String freqText;

    /** 单位：%/‰/元/笔…；状态型为 NULL。 */
    @TableField(updateStrategy = FieldStrategy.ALWAYS)
    private String unit;

    /** 展示小数位。 */
    private Integer scale;

    /** 比率型分子口径。 */
    private String numeratorDesc;

    /** 比率型分母口径。 */
    private String denominatorDesc;

    /** 数仓宽表/视图名。 */
    private String srcTable;

    /** 口径 SQL 在数仓仓库的路径（编码由它的文件名推导）。 */
    private String srcSqlPath;

    /** 口径 SQL 正文。**只读**：大数据团队回填，平台不生成也不改写。 */
    @TableField(updateStrategy = FieldStrategy.NEVER)
    private String sqlText;

    /** 归口团队。 */
    private String ownerCode;

    /** 可见性：PUBLISHED / DRAFT。只有 PUBLISHED 可被规则引用。 */
    private IndicatorVisibility visibility;

    /** 运行状态：ONLINE / OFFLINE / PAUSED。 */
    private IndicatorStatus status;
}

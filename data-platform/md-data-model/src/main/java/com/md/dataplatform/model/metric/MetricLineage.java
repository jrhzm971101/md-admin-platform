package com.md.dataplatform.model.metric;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

import java.io.Serializable;

/**
 * 指标血缘节点（{@code md-data-platform.metric_lineage}）。
 *
 * <p>两类来源，语义分开（详见 {@code docs/data/db/md_data.sql} 第六节）：
 * {@code direction=UPSTREAM 且 nodeType=VIEW} 的那一行是平台自动维护的
 * （= {@code MetricDef.srcTable}，值的物理来源）；其余行由数据团队登记，平台不猜、也不覆盖。
 *
 * <p>表里只有 {@code created_at}、没有 {@code updated_at}，所以不继承 {@code BaseEntity}：
 * 继承一个带 {@code updatedAt} 的基类会让人以为这张表能记"最后修改时间"。
 * {@code created_at} 由 DDL 默认值填充，平台从不读它，故不映射。
 */
@Data
@TableName("metric_lineage")
public class MetricLineage implements Serializable {

    /** 主键，数据库自增。 */
    @TableId(value = "id", type = IdType.AUTO)
    private Long id;

    /** 所属指标 {@code metric_def.id}。 */
    private Long metricId;

    /** 方向：UPSTREAM=上游来源，DOWNSTREAM=下游消费。 */
    private LineageDirection direction;

    /** 节点名：表名 / 视图名 / 应用数据集名。 */
    private String node;

    /** 节点类型：VIEW=数仓宽表 ODS=贴源层 DWD/DWS=中间层 APP=下游应用或看板。 */
    private String nodeType;

    /** 同方向内展示顺序。 */
    private Integer sortNo;
}

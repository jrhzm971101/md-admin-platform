package com.md.dataplatform.model.metric;

import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

import java.io.Serializable;

/**
 * 指标标签（{@code md-data-platform.metric_tag}）。
 *
 * <p>主键是 {@code (metric_id, tag_name)} 复合键，没有单列代理主键 —— 因此**不要**用
 * {@code selectById} / {@code updateById} 这类按主键操作的方法，它们对本表没有意义。
 * 读写一律按 {@code metric_id} 成批进行，见 {@code MetricTagMapper}。
 */
@Data
@TableName("metric_tag")
public class MetricTag implements Serializable {

    /** 所属指标 {@code metric_def.id}。 */
    private Long metricId;

    /** 标签名：漏斗 / 核心 / 资产质量 … */
    private String tagName;
}

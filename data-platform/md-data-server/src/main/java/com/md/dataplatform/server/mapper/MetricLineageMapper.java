package com.md.dataplatform.server.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.md.dataplatform.model.metric.MetricLineage;

/**
 * 指标血缘的 Mapper（{@code metric_lineage}）。
 *
 * <p>单列自增主键 + 常规增删查，所以继承 {@link BaseMapper}，不写 SQL。
 * 唯一的约束在调用方：重建「上游=宽表」那行时必须带上 {@code direction=UPSTREAM}
 * 且 {@code nodeType=VIEW} 两个条件，否则会把数据团队人工登记的 ODS/DWD 节点一起删掉。
 */
public interface MetricLineageMapper extends BaseMapper<MetricLineage> {
}

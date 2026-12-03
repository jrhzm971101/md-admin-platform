package com.md.dataplatform.model.rsp;

import com.md.dataplatform.model.metric.Grain;
import com.md.dataplatform.model.metric.IndicatorKind;
import com.md.dataplatform.model.metric.IndicatorStatus;
import com.md.dataplatform.model.metric.IndicatorVisibility;

import java.io.Serializable;
import java.time.LocalDateTime;
import java.util.List;

/**
 * 指标字典列表项，字段与前端 IndicatorSummary 逐字段对应。
 *
 * <p>字段名与枚举取值就是前后端契约，改名等于改接口 —— 由 IndicatorContractTest 锁住，
 * 不靠「记得同步改前端」。
 *
 * <p>两个字段的来源需要特别说明：
 * <ul>
 *   <li>baseValue：不是字典字段。它是该指标在权威层 metric_fact 里的最新取值。
 *       字典表里没有也不该有这一列 —— 口径与取值是两件事，取值天天变，口径不该跟着变。</li>
 *   <li>ruleCount：启用中的告警规则引用数，来自 alert_rule / alert_rule_condition。</li>
 * </ul>
 *
 * @param id          主键
 * @param name        指标名
 * @param desc        口径说明
 * @param type        页面分类
 * @param granularity 粒度
 * @param freq        调度频率文案
 * @param project     站点
 * @param table       宽表/视图名
 * @param sql         口径 SQL 路径
 * @param status      运行状态
 * @param baseValue   最新取值：数值型是 BigDecimal，状态型是枚举编码字符串，无数据时为 null
 * @param unit        单位，状态型为空串
 * @param owner       归口团队
 * @param tags        标签
 * @param visibility  可见性
 * @param ruleCount   引用本指标的启用规则数
 * @param updatedAt   字典最近更新时间
 */
public record IndicatorRsp(Long id,
                           String name,
                           String desc,
                           IndicatorKind type,
                           Grain granularity,
                           String freq,
                           String project,
                           String table,
                           String sql,
                           IndicatorStatus status,
                           Object baseValue,
                           String unit,
                           String owner,
                           List<String> tags,
                           IndicatorVisibility visibility,
                           int ruleCount,
                           LocalDateTime updatedAt) implements Serializable {
}

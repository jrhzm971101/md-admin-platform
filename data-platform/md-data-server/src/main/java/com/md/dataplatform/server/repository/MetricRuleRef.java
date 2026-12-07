package com.md.dataplatform.server.repository;

/**
 * 「哪条启用中的规则引用了哪个指标」的一行记录（alert_rule_condition ⋈ alert_rule）。
 *
 * <p>只服务于指标字典页面的「关联告警」计数：引用关系按指标分组后取 size，
 * 因此这里刻意不带规则名、阈值等语义字段 —— 那些属于规则模块，见 docs/data/db/md_data.sql 第九节。
 *
 * @param metricId 被引用的指标 {@code metric_def.id}
 * @param ruleId   引用它的启用规则 {@code alert_rule.id}
 */
public record MetricRuleRef(Long metricId, Long ruleId) {
}

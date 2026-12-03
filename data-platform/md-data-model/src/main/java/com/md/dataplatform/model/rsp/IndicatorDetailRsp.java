package com.md.dataplatform.model.rsp;

import com.md.dataplatform.model.metric.Grain;
import com.md.dataplatform.model.metric.IndicatorKind;
import com.md.dataplatform.model.metric.IndicatorStatus;
import com.md.dataplatform.model.metric.IndicatorVisibility;

import java.io.Serializable;
import java.time.LocalDateTime;
import java.util.List;

/**
 * 指标详情，字段与前端 IndicatorDetail 逐字段对应。
 *
 * <p>前 17 个字段是 IndicatorRsp 的超集，必须保持一致。record 不能继承，
 * 所以这里是复制而不是继承 —— IndicatorContractTest 会断言两边字段集合的关系，
 * 避免哪天只给其中一个加了字段。
 *
 * <p>四个详情专属字段的来源，以及「没有数据时给什么」：
 * <ul>
 *   <li>series：权威层 metric_fact 里未下钻（dim_channel=ALL 且 dim_customer_segment=ALL）
 *       的每日末值。缺失的业务日直接不出现，绝不补 0 —— 补 0 会被读成「指标掉到 0」。</li>
 *   <li>ruleIds：引用本指标的启用规则 id 列表。空列表表示「暂时没人引用」，是真实结论，
 *       不是查询失败。</li>
 *   <li>sqlText：字典里登记的口径 SQL 正文。未回填时返回带「待回填」标记的占位文本，
 *       不会静默返回空串让人以为字段没接上。</li>
 *   <li>lastCheck：最近一次自检结论，恒不为 null —— 前端会直接读 lastCheck.ok。
 *       没自检过时返回 ok=false 并说明「尚无自检记录」。</li>
 * </ul>
 */
public record IndicatorDetailRsp(Long id,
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
                                 LocalDateTime updatedAt,
                                 List<IndicatorPointRsp> series,
                                 List<Long> ruleIds,
                                 String sqlText,
                                 IndicatorLineageRsp lineage,
                                 IndicatorCheckRsp lastCheck) implements Serializable {
}

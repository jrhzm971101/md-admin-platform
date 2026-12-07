package com.md.dataplatform.model.metric;

/**
 * 指标聚合语义（metric_def.agg_type，事实表冗余列同名）。
 *
 * <p>它回答「这个值怎么 roll-up」，是报表聚合的唯一依据。最容易出错的两条：
 * <ul>
 *   <li>比率型不能求平均：avg(比率) != sum(分子)/sum(分母)，跨天与跨维度必须回到分子分母重算；</li>
 *   <li>快照型不能求和：在贷余额求和没有意义，只能用 LAST。</li>
 * </ul>
 */
public enum MetricAggType {

    /** 流量型求和：交易总额、交易笔数。 */
    SUM,

    /** 计数。 */
    COUNT,

    /** 比率型：必须同时有分子分母口径。 */
    RATIO,

    /** 均值：耗时、PSI 这类。 */
    AVG,

    /** 快照取期末值：余额、状态。 */
    LAST,

    /** 取极值。 */
    MAX;

    /**
     * 按「页面分类 + 单位」推导聚合语义。
     *
     * <p>这是默认值而非定论：快照型与流量型的区分是语义判断（在贷余额不该求和、
     * 交易总额该求和），两者单位可能完全一样，光看分类推不出来。
     * 因此推导结果只用于让草稿有个合理起点，发布前必须由大数据团队复核 ——
     * 见 docs/data/db/md_data.sql 文件头的 [2]。
     */
    public static MetricAggType derive(IndicatorKind kind, String unit) {
        if (kind == IndicatorKind.STATE) {
            return LAST;
        }
        if (unit == null) {
            return SUM;
        }
        String trimmed = unit.trim();
        if ("%".equals(trimmed) || "‰".equals(trimmed)) {
            return RATIO;
        }
        return SUM;
    }
}

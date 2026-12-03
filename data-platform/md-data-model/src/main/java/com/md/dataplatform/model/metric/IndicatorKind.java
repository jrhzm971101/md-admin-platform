package com.md.dataplatform.model.metric;

import java.util.Locale;

/**
 * 指标在页面上展示的「类型」分类（{@code metric_def.indicator_kind}）。
 *
 * <p><b>它与 {@link MetricValueType} 是两个维度，不要合并：</b>
 * <ul>
 *   <li>{@code indicator_kind} 只回答「这个指标属于哪一类展示分组」，供页面筛选；</li>
 *   <li>{@code value_type} 回答「这个值长什么样」，决定落库列（value_num 还是 value_code）与聚合方式。</li>
 * </ul>
 * 最容易搞错的是 STATISTICAL：交易总额、交易笔数、资金沉淀余额在页面上归「统计」，
 * 但它们的值形态依然是 NUMBER —— 把 STATISTICAL 当成第三种值形态会直接导致
 * 「按类型选错了存储列」这种静默错数。
 */
public enum IndicatorKind {

    /** 数值型：比率、计数、耗时等。 */
    NUMERIC,

    /** 状态型：取值为枚举编码（value_type=STATE）。 */
    STATE,

    /** 统计型：规模量（金额/笔数/余额），展示上单列一组，值形态仍是 NUMBER。 */
    STATISTICAL;

    /** 宽松解析（忽略大小写与空白），无法识别返回 null —— 未知取值必须显式失败，不许兜底。 */
    public static IndicatorKind parse(String text) {
        if (text == null) {
            return null;
        }
        try {
            return valueOf(text.trim().toUpperCase(Locale.ROOT));
        } catch (IllegalArgumentException e) {
            return null;
        }
    }
}

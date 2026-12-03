package com.md.dataplatform.model.metric;

import java.util.Locale;

/**
 * 指标的值形态（{@code metric_def.value_type}，事实表冗余列同名）。
 *
 * <p>由 {@link IndicatorKind} 推导，不允许页面上单独填 —— 一个指标同时被声明为
 * 「状态型展示分类」和「数值型取值」是自相矛盾的，让两侧都能独立填就会漂移。
 */
public enum MetricValueType {

    /** 数值型：落在 {@code metric_fact.value_num}。 */
    NUMBER,

    /** 状态型：落在 {@code metric_fact.value_code}，取值受 {@code metric_state_enum} 约束。 */
    STATE;

    /** 按页面分类推导值形态。 */
    public static MetricValueType of(IndicatorKind kind) {
        return kind == IndicatorKind.STATE ? STATE : NUMBER;
    }

    /** 宽松解析，无法识别返回 null。 */
    public static MetricValueType parse(String text) {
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

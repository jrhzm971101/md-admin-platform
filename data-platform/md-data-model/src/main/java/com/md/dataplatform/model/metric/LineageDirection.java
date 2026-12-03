package com.md.dataplatform.model.metric;

import java.util.Locale;

/** 血缘方向（{@code metric_lineage.direction}）。 */
public enum LineageDirection {

    /** 上游来源：这张指标的值是从哪儿算出来的。 */
    UPSTREAM,

    /** 下游消费：改了这条指标会影响谁。 */
    DOWNSTREAM;

    /** 宽松解析，无法识别返回 null。 */
    public static LineageDirection parse(String text) {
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

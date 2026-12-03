package com.md.dataplatform.model.metric;

import java.util.Locale;

/**
 * 指标粒度。
 *
 * <p>与 Doris 契约表 {@code ads.metric_fact.grain} 的取值一一对应，跨团队不可改名。
 * 粒度决定两件事：① 同步任务的拉取频率；② 告警评估时"多久没更新算过期"。
 * 两者都只由「该粒度的数据变化有多快」决定，不由评估周期决定。
 */
public enum Grain {

    /** 实时：上游持续写入，数据变化最快。 */
    REALTIME,

    /** 小时级：整点出数。 */
    HOURLY,

    /** 日级：日终批，通常次日凌晨到齐。 */
    DAILY;

    /** 宽松解析（忽略大小写与空白），无法识别时返回 null —— 未知粒度必须显式失败，不许兜底成 DAILY。 */
    public static Grain parse(String text) {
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

package com.md.dataplatform.model.metric;

import java.util.Locale;

/**
 * 指标运行状态（{@code metric_def.status}）。
 *
 * <p>只描述「这条指标当前能不能取到值」，与 {@link IndicatorVisibility} 分开：
 * 一个已发布（PUBLISHED）的指标可以因为上游没跑而处于 PAUSED，这两件事的处置人完全不同 ——
 * 前者要改口径走审核，后者要找大数据团队看调度。
 */
public enum IndicatorStatus {

    /** 正常供数。 */
    ONLINE,

    /** 已下线：不再同步，也不允许被新规则引用。 */
    OFFLINE,

    /** 暂停：口径待确认或上游停摆。新建指标默认落这个状态。 */
    PAUSED;

    /** 宽松解析，无法识别返回 null。 */
    public static IndicatorStatus parse(String text) {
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

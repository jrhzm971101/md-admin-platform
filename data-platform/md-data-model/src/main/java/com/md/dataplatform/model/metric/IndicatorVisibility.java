package com.md.dataplatform.model.metric;

import java.util.Locale;

/**
 * 指标可见性（{@code metric_def.visibility}）。
 *
 * <p>只有 PUBLISHED 的指标允许被告警规则引用：草稿的口径随时会变，
 * 让规则挂上去等于把「会变的口径」写进了告警判断里。
 */
public enum IndicatorVisibility {

    /** 已发布，可被规则引用。 */
    PUBLISHED,

    /** 草稿，仅能编辑与预览。页面新建指标一律先落草稿。 */
    DRAFT;

    /** 宽松解析，无法识别返回 null。 */
    public static IndicatorVisibility parse(String text) {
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

package com.md.dataplatform.server.util;

import com.md.dataplatform.model.metric.Grain;
import com.md.dataplatform.model.metric.IndicatorKind;

import java.util.Locale;
import java.util.regex.Pattern;

/**
 * 指标字典的推导规则（纯函数，可单测）。
 *
 * <p>这里集中了所有「服务端替用户猜的东西」。放在一个类里是为了让这些猜测可枚举、可测试、可被 review —
 * 猜错的地方集中在一处，比散落在 service 的 if 里好找。
 */
public final class IndicatorRules {

    /** 指标编码允许的形态：小写字母开头，后接小写字母 / 数字 / 下划线。 */
    private static final Pattern METRIC_CODE = Pattern.compile("[a-z][a-z0-9_]{0,62}");

    private static final String SQL_SUFFIX = ".sql";

    private IndicatorRules() {
    }

    /**
     * 从口径 SQL 路径推导指标编码（metric_code）。
     *
     * <p>取路径最后一段并去掉 .sql 后缀，例如 {@code etl/ug/reg_success_rate.sql -> reg_success_rate}。
     * 与大数据团队现有命名保持一致，不另造一套。
     *
     * <p>推不出来时**直接失败**，不做兜底（比如拿指标名转拼音）：metric_code 是跨团队契约键，
     * 猜出来的编码一旦落库，远端 Doris 里就没有对应数据，而页面会显示成「暂无数据」——
     * 一个看起来像"还没同步"的错误，最难查。
     *
     * @return 推导出的编码；无法推导时返回 null，由调用方决定报什么错
     */
    public static String deriveMetricCode(String sqlPath) {
        if (sqlPath == null) {
            return null;
        }
        String path = sqlPath.trim().replace('\\', '/');
        int slash = path.lastIndexOf('/');
        String file = slash >= 0 ? path.substring(slash + 1) : path;
        if (file.toLowerCase(Locale.ROOT).endsWith(SQL_SUFFIX)) {
            file = file.substring(0, file.length() - SQL_SUFFIX.length());
        }
        if (!METRIC_CODE.matcher(file).matches()) {
            return null;
        }
        return file;
    }

    /** 调度频率文案。页面展示用，与 mock 的取值保持一致（每日08:00 / 每小时 / 实时）。 */
    public static String freqTextOf(Grain grain) {
        if (grain == null) {
            return null;
        }
        return switch (grain) {
            case DAILY -> "每日08:00";
            case HOURLY -> "每小时";
            case REALTIME -> "实时";
        };
    }

    /**
     * 展示小数位。
     *
     * <p>状态型给 4 是历史约定（状态编码用 value_code 存，scale 只影响数值列），
     * 比率型给 2，其余整数型给 0 —— 与 mock 种子里逐条对齐过的取值一致。
     */
    public static int scaleOf(IndicatorKind kind, String unit) {
        if (kind == IndicatorKind.STATE) {
            return 4;
        }
        String trimmed = unit == null ? "" : unit.trim();
        return isRatioUnit(trimmed) ? 2 : 0;
    }

    /** 单位归一：NULL 与空白统一成空串，避免页面拿到 null 后渲染成 "null"。 */
    public static String normalizeUnit(String unit) {
        return unit == null ? "" : unit.trim();
    }

    private static boolean isRatioUnit(String unit) {
        return "%".equals(unit) || "‰".equals(unit);
    }
}

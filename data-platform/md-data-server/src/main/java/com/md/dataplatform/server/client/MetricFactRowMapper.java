package com.md.dataplatform.server.client;

import com.md.dataplatform.model.metric.Grain;
import com.md.dataplatform.model.metric.MetricFactRow;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.OffsetDateTime;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.Map;
import java.util.regex.Pattern;

/**
 * Doris 行 → {@link MetricFactRow} 的 A/B/C 组映射。
 *
 * <p>三条原则：
 * <ol>
 *   <li>**不猜**：粒度不认识的直接抛；{@code stat_time} 解析不出来的直接抛。
 *       它们都是 NOT NULL 语义的主键组成部分，兜底成默认值会让"这一行到底属于谁"变成玄学。</li>
 *   <li>**不改数**：数值原样搬运（只做小数位对齐到 6 位，与 DECIMAL(24,6) 一致）。</li>
 *   <li>**不补零**：上游给 null 就留 null。缺失和 0 必须能区分。</li>
 * </ol>
 *
 * <p>D 组（UTC 换算）与 E 组（字典冗余）不在这里做：前者需要区域时区，
 * 后者需要查本地 metric_def —— 都由同步服务在写库前补上。
 */
public final class MetricFactRowMapper {

    private static final DateTimeFormatter DATE_TIME =
            DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss");

    /** 形如 {@code +03:00} / {@code +0300} / 结尾的 {@code Z}。 */
    private static final Pattern OFFSET_SUFFIX = Pattern.compile(".*([+-]\\d{2}:?\\d{2}|Z)$");

    private MetricFactRowMapper() {
    }

    /**
     * @param raw          Doris 行
     * @param projectCode  本次查询的站点（作为缺列时的兜底，同时用于交叉校验）
     * @param zone         区域时区（仅用于把带偏移的时间字符串归一到本地墙上时间）
     */
    public static MetricFactRow fromDoris(Map<String, Object> raw, String projectCode, ZoneId zone) {
        MetricFactRow row = new MetricFactRow();

        row.setStatDate(toLocalDate(required(raw, "stat_date"), "stat_date"));

        String rawProject = toText(raw.get("project_code"));
        String effectiveProject = (rawProject == null || rawProject.isBlank()) ? projectCode : rawProject;
        if (!effectiveProject.equals(projectCode)) {
            throw new MagicPayloadException("返回行的 project_code=" + effectiveProject
                    + " 与本次查询的站点 " + projectCode + " 不一致 —— 拒绝跨站点混入");
        }
        row.setProjectCode(effectiveProject);

        row.setMetricCode(toText(required(raw, "metric_code")));

        String rawGrain = toText(required(raw, "grain"));
        Grain grain = Grain.parse(rawGrain);
        if (grain == null) {
            throw new MagicPayloadException("未知粒度 grain=" + rawGrain
                    + "（期望 REALTIME/HOURLY/DAILY）—— 拒绝猜测，请先确认契约");
        }
        row.setGrain(grain);

        row.setStatTime(toLocalDateTime(required(raw, "stat_time"), zone, "stat_time"));
        row.setDimChannel(dimValue(raw.get("dim_channel")));
        row.setDimCustomerSegment(dimValue(raw.get("dim_customer_segment")));

        row.setValueNum(toDecimal(raw.get("value_num")));
        row.setValueCode(toText(raw.get("value_code")));
        row.setNumerator(toDecimal(raw.get("numerator")));
        row.setDenominator(toDecimal(raw.get("denominator")));

        row.setEtlBatchId(toText(raw.get("etl_batch_id")));
        row.setCalcVersion(toText(raw.get("calc_version")));
        row.setEtlTime(toLocalDateTime(raw.get("etl_time"), zone, "etl_time"));

        return row;
    }

    /** 未下钻维度的哨兵值。空串/NULL 一律归一到 {@code 'ALL'}，与契约一致。 */
    public static String dimValue(Object value) {
        String text = toText(value);
        return (text == null || text.isBlank()) ? "ALL" : text;
    }

    private static Object required(Map<String, Object> raw, String column) {
        Object value = raw.get(column);
        if (value == null) {
            throw new MagicPayloadException("返回行缺少必需列 " + column + "，实际列: " + raw.keySet()
                    + " —— 请检查 SELECT 列表与契约表是否一致");
        }
        return value;
    }

    public static String toText(Object value) {
        if (value == null) {
            return null;
        }
        String text = value.toString().trim();
        return text.isEmpty() || "null".equalsIgnoreCase(text) ? null : text;
    }

    /** 数值归一：null 安全 + 对齐 DECIMAL(24,6) 的小数位。 */
    public static BigDecimal toDecimal(Object value) {
        if (value == null) {
            return null;
        }
        BigDecimal decimal;
        if (value instanceof BigDecimal bd) {
            decimal = bd;
        } else if (value instanceof Number number) {
            decimal = new BigDecimal(number.toString());
        } else {
            String text = value.toString().trim();
            if (text.isEmpty() || "null".equalsIgnoreCase(text)) {
                return null;
            }
            try {
                decimal = new BigDecimal(text);
            } catch (NumberFormatException e) {
                throw new MagicPayloadException("数值列内容无法解析: " + text);
            }
        }
        // 与 DDL 的 DECIMAL(24,6) 对齐，避免"MySQL 悄悄四舍五入、ES 却没舍"造成两侧不一致
        return decimal.setScale(6, RoundingMode.HALF_UP);
    }

    /** 整数值，null/空 → null（缺失不是 0）。 */
    public static Integer toInteger(Object value) {
        if (value == null) {
            return null;
        }
        if (value instanceof Number number) {
            return number.intValue();
        }
        String text = toText(value);
        if (text == null) {
            return null;
        }
        try {
            return new BigDecimal(text).intValue();
        } catch (NumberFormatException e) {
            throw new MagicPayloadException("整数列内容无法解析: " + text);
        }
    }

    public static LocalDate toLocalDate(Object value, String column) {
        String text = toText(value);
        if (text == null) {
            throw new MagicPayloadException("列 " + column + " 为空");
        }
        try {
            return LocalDate.parse(normalize(text).substring(0, 10));
        } catch (RuntimeException e) {
            throw new MagicPayloadException("列 " + column + " 无法解析为日期: " + text);
        }
    }

    /**
     * 容错解析时间列。
     *
     * <p>支持 {@code yyyy-MM-dd}、{@code yyyy-MM-dd HH:mm:ss}、ISO 的 {@code T} 分隔，
     * 以及带时区偏移的形式（带偏移时换算成区域本地墙上时间）。
     */
    public static LocalDateTime toLocalDateTime(Object value, ZoneId zone, String column) {
        String text = toText(value);
        if (text == null) {
            if ("etl_time".equals(column)) {
                // etl_time 只是溯源信息，允许为空；stat_time 是主键一部分，不允许
                return null;
            }
            throw new MagicPayloadException("列 " + column + " 为空");
        }
        String normalized = normalize(text);
        try {
            if (OFFSET_SUFFIX.matcher(text).matches()) {
                return OffsetDateTime.parse(text.contains("T") ? text : text.replace(' ', 'T'))
                        .atZoneSameInstant(zone)
                        .toLocalDateTime();
            }
            if (normalized.length() == 10) {
                return LocalDate.parse(normalized).atStartOfDay();
            }
            return LocalDateTime.parse(normalized, DATE_TIME);
        } catch (RuntimeException e) {
            throw new MagicPayloadException("列 " + column + " 无法解析为时间: " + text);
        }
    }

    private static String normalize(String text) {
        String normalized = text.replace('T', ' ').trim();
        int dot = normalized.indexOf('.');
        if (dot > 0) {
            normalized = normalized.substring(0, dot);
        }
        return normalized;
    }
}

package com.md.dataplatform.server.util;

import com.md.dataplatform.model.metric.Grain;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;

/**
 * 生成对区域 Doris（经 Magic API）执行的只读 SQL。
 *
 * <p>三条约束写死在生成器里，避免调用方各写各的：
 *
 * <ol>
 *   <li><b>显式列出列名</b>，不用 {@code SELECT *}：契约表加了新列时，
 *       {@code *} 会把我们没预期的列默默带回来；显式列名则会在映射阶段直接报缺列。</li>
 *   <li><b>必须带 {@code stat_date} 范围</b>：这是 Doris 的分区裁剪条件。
 *       少了它，每次增量拉取都会扫全部分区，把上游拖垮。</li>
 *   <li><b>{@code LIMIT} 一律 {@code limit+1}</b>：多取一行用于探测截断。
 *       截断是静默的 —— 少了这个 +1，我们会把"只拿到一半"当成"就这么多"。</li>
 * </ol>
 */
public final class DorisSqlBuilder {

    private static final DateTimeFormatter DATE = DateTimeFormatter.ofPattern("yyyy-MM-dd");
    private static final DateTimeFormatter DATE_TIME = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss");

    private static final String FACT_COLUMNS = """
            stat_date, project_code, metric_code, grain, stat_time,
                   dim_channel, dim_customer_segment,
                   value_num, value_code, numerator, denominator,
                   etl_batch_id, calc_version, etl_time""";

    private DorisSqlBuilder() {
    }

    /**
     * 拉取指标事实。
     *
     * @param cursorTime  本地水位；为 null 表示首次同步，不追加 {@code etl_time} 条件
     * @param lookbackDays 回看窗口（分区裁剪用）
     * @param dayFilter   非 null 时只取这一天（窗口被截断后的按天拆分重查）
     * @param limit       期望行数上限，实际 {@code LIMIT limit+1}
     */
    public static String factQuery(String projectCode, Grain grain, LocalDateTime cursorTime,
                                   int lookbackDays, ZoneId zone, LocalDate dayFilter, int limit) {
        LocalDate today = RegionTimeZones.today(zone);
        LocalDate from = today.minusDays(Math.max(lookbackDays, 0));

        StringBuilder sql = new StringBuilder()
                .append("SELECT ").append(FACT_COLUMNS).append('\n')
                .append("FROM ads.metric_fact\n")
                .append("WHERE project_code = ").append(quote(projectCode)).append('\n')
                .append("  AND grain = ").append(quote(grain.name())).append('\n')
                .append("  AND stat_date >= ").append(quote(from.format(DATE))).append('\n')
                .append("  AND stat_date <= ").append(quote(today.format(DATE))).append('\n');

        if (dayFilter != null) {
            sql.append("  AND stat_date = ").append(quote(dayFilter.format(DATE))).append('\n');
        }
        if (cursorTime != null) {
            // 用 >= 而不是 >：同一 etl_time 可能有多行，边界行重复拉取无害（upsert 幂等），
            // 用 > 反而会在"同一时刻多行"时丢数据。
            sql.append("  AND etl_time >= ").append(quote(cursorTime.format(DATE_TIME))).append('\n');
        }
        sql.append("ORDER BY etl_time\n");
        sql.append("LIMIT ").append(limit + 1);
        return sql.toString();
    }

    /**
     * 拉取批次到齐状态（镜像到本地闸门表）。
     *
     * <p>注意 {@code status} / {@code expected_metric_cnt} / {@code loaded_metric_cnt} 是
     * <b>上游自报</b>的数字；本地再用自己数出来的行数交叉校验 —— 两者不一致就是"上游说齐了但没齐"。
     */
    public static String batchQuery(String projectCode, Grain grain,
                                    LocalDate from, LocalDate to, int limit) {
        return """
                SELECT stat_date, grain, batch_id, status, expected_metric_cnt, loaded_metric_cnt
                FROM ads.metric_etl_batch
                WHERE project_code = %s
                  AND grain = %s
                  AND stat_date >= %s
                  AND stat_date <= %s
                ORDER BY stat_date
                LIMIT %d""".formatted(
                quote(projectCode), quote(grain.name()),
                quote(from.format(DATE)), quote(to.format(DATE)), limit + 1);
    }

    /** 单日重建用：只取该天、不带 etl_time 条件（要的是整天快照，不是增量）。 */
    public static String factDayQuery(String projectCode, Grain grain, LocalDate statDate, int limit) {
        return """
                SELECT %s
                FROM ads.metric_fact
                WHERE project_code = %s
                  AND grain = %s
                  AND stat_date = %s
                ORDER BY metric_code, stat_time, dim_channel, dim_customer_segment
                LIMIT %d""".formatted(FACT_COLUMNS, quote(projectCode), quote(grain.name()),
                quote(statDate.format(DATE)), limit + 1);
    }

    /** SQL 字符串字面量转义。站点编码来自配置，仍然转义 —— 拼 SQL 的地方不留任何例外。 */
    static String quote(String value) {
        return "'" + value.replace("'", "''") + "'";
    }
}

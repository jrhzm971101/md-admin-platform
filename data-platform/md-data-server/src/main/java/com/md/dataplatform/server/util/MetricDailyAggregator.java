package com.md.dataplatform.server.util;

import com.md.dataplatform.model.metric.MetricAggType;
import com.md.dataplatform.model.rsp.IndicatorPointRsp;
import com.md.dataplatform.server.repository.MetricSeriesRow;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/**
 * 把权威层的原始行聚合成「逐日一个点」的走势序列。
 *
 * <p>做成纯函数（不碰数据库）是刻意的：这里每一条规则错了都会在图表上安静地画出一条错的线，
 * 而图表的错最不容易被发现 —— 所以必须能脱离数据库逐条单测。
 *
 * <p>三条不能妥协的规则：
 * <ol>
 *   <li><b>按 agg_type 聚合，不是无脑取末值</b>：SUM 型（交易总额）一天里多个小时值要相加才是当日总量，
 *       取末值会得到「当天最后一个小时的值」；AVG 型（耗时）要平均；LAST 型（余额、状态）才取末值。</li>
 *   <li><b>比率型不能用百分比求平均</b>：{@code avg(98.5, 90.0) != sum(分子)/sum(分母)}。
 *       必须回到分子分母重算；分子分母不齐时**跳过该日**而不是退化成取末值 ——
 *       换一种口径补一个点，比少一个点更坏。</li>
 *   <li><b>缺数据不补点</b>：没有数据的业务日直接不出现在序列里。补 0 会被读成「指标掉到 0」，
 *       这是监控里最容易被误判成业务事故的一种假象。</li>
 * </ol>
 *
 * <p>所有「跳过了什么、为什么跳过」都通过 {@link DailySeries#notes()} 返回，由调用方写日志，
 * 不允许静默丢弃。
 */
public final class MetricDailyAggregator {

    private static final BigDecimal HUNDRED = new BigDecimal("100");

    /** 除法保留位数。与 metric_fact.value_num 的 DECIMAL(24,6) 一致。 */
    private static final int DIVIDE_SCALE = 6;

    private MetricDailyAggregator() {
    }

    /**
     * 逐日聚合结果。
     *
     * @param points 点位，按业务日升序
     * @param notes  被跳过的日期及原因（空表示每天都有值）
     */
    public record DailySeries(List<IndicatorPointRsp> points, List<String> notes) {
    }

    /**
     * @param rows    同一指标、同一时间窗内的未下钻原始行（按 stat_date, stat_time 升序）
     * @param aggType 字典声明的聚合语义；为 null 时不猜，直接返回空序列并给出说明
     */
    public static DailySeries daily(List<MetricSeriesRow> rows, MetricAggType aggType) {
        List<IndicatorPointRsp> points = new ArrayList<>();
        List<String> notes = new ArrayList<>();
        if (aggType == null) {
            notes.add("字典未声明 agg_type，无法确定逐日聚合方式，走势留空而不是随便挑一种");
            return new DailySeries(points, notes);
        }
        if (rows == null || rows.isEmpty()) {
            return new DailySeries(points, notes);
        }

        Map<LocalDate, List<MetricSeriesRow>> byDay = new LinkedHashMap<>();
        for (MetricSeriesRow row : rows) {
            if (row.statDate() == null) {
                continue;
            }
            byDay.computeIfAbsent(row.statDate(), key -> new ArrayList<>()).add(row);
        }

        for (Map.Entry<LocalDate, List<MetricSeriesRow>> entry : byDay.entrySet()) {
            BigDecimal value = aggregateDay(entry.getValue(), aggType, entry.getKey(), notes);
            if (value != null) {
                points.add(new IndicatorPointRsp(entry.getKey().toString(), value));
            }
        }
        return new DailySeries(points, notes);
    }

    private static BigDecimal aggregateDay(List<MetricSeriesRow> dayRows, MetricAggType aggType,
                                           LocalDate day, List<String> notes) {
        if (aggType == MetricAggType.RATIO) {
            return aggregateRatio(dayRows, day, notes);
        }
        List<BigDecimal> values = dayRows.stream()
                .map(MetricSeriesRow::valueNum)
                .filter(Objects::nonNull)
                .toList();
        if (values.isEmpty()) {
            notes.add(day + " 没有数值型取值（value_num 全为空），已跳过该日");
            return null;
        }
        return switch (aggType) {
            case SUM, COUNT -> values.stream().reduce(BigDecimal.ZERO, BigDecimal::add);
            case AVG -> values.stream().reduce(BigDecimal.ZERO, BigDecimal::add)
                    .divide(BigDecimal.valueOf(values.size()), DIVIDE_SCALE, RoundingMode.HALF_UP);
            case MAX -> values.stream().max(BigDecimal::compareTo).orElseThrow();
            case LAST -> values.get(values.size() - 1);
            case RATIO -> aggregateRatio(dayRows, day, notes);
        };
    }

    /**
     * 比率型：{@code sum(分子) / sum(分母) * 100}。
     *
     * <p>value_num 里存的是百分数（98.5 表示 98.5%），所以重算结果也要乘 100 才对得上量纲。
     * 只要有任意一行缺分子或分母，就整日跳过 —— 用不完整的分子分母算出来的比率
     * 会呈现成一个「看起来合理」的数字，比留空危险得多。
     */
    private static BigDecimal aggregateRatio(List<MetricSeriesRow> dayRows, LocalDate day, List<String> notes) {
        BigDecimal numerator = BigDecimal.ZERO;
        BigDecimal denominator = BigDecimal.ZERO;
        for (MetricSeriesRow row : dayRows) {
            if (row.numerator() == null || row.denominator() == null) {
                notes.add(day + " 存在缺少 numerator/denominator 的行，已跳过该日"
                        + "（比率不能对百分比求平均，也无法在不完整的分子分母上重算）");
                return null;
            }
            numerator = numerator.add(row.numerator());
            denominator = denominator.add(row.denominator());
        }
        if (denominator.signum() == 0) {
            notes.add(day + " 分母合计为 0，无法计算比率，已跳过该日");
            return null;
        }
        return numerator.multiply(HUNDRED).divide(denominator, DIVIDE_SCALE, RoundingMode.HALF_UP);
    }
}

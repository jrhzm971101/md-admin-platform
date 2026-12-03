package com.md.dataplatform.server.util;

import com.md.dataplatform.model.metric.MetricAggType;
import com.md.dataplatform.model.rsp.IndicatorPointRsp;
import com.md.dataplatform.server.repository.MetricSeriesRow;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * 逐日聚合规则测试。这些断言全都对应「画错一条线、而且看不出来」的场景，
 * 所以宁可写得啰嗦也要把每一条口径固定下来。
 */
class MetricDailyAggregatorTest {

    private static final LocalDate D1 = LocalDate.of(2026, 9, 20);
    private static final LocalDate D2 = LocalDate.of(2026, 9, 21);

    @Test
    @DisplayName("SUM 型：一天里多个小时值要相加，不能取末值")
    void sumAcrossHours() {
        List<MetricSeriesRow> rows = List.of(
                hour(D1, 1, "100"),
                hour(D1, 2, "150"),
                hour(D1, 3, "250"));

        MetricDailyAggregator.DailySeries series = MetricDailyAggregator.daily(rows, MetricAggType.SUM);

        assertThat(series.points()).containsExactly(point(D1, "500"));
        assertThat(series.notes()).isEmpty();
    }

    @Test
    @DisplayName("LAST 型：快照取当日末值，不是求和")
    void lastTakesLatestOfDay() {
        List<MetricSeriesRow> rows = List.of(
                hour(D1, 1, "100"),
                hour(D1, 2, "150"),
                hour(D1, 23, "180"));

        assertThat(MetricDailyAggregator.daily(rows, MetricAggType.LAST).points())
                .containsExactly(point(D1, "180"));
    }

    @Test
    @DisplayName("AVG 型：按小时平均")
    void avgAveragesHours() {
        List<MetricSeriesRow> rows = List.of(
                hour(D1, 1, "80"),
                hour(D1, 2, "100"),
                hour(D1, 3, "120"));

        assertThat(MetricDailyAggregator.daily(rows, MetricAggType.AVG).points())
                .containsExactly(point(D1, "100.000000"));
    }

    @Test
    @DisplayName("MAX 型：取当日最大值")
    void maxTakesPeak() {
        List<MetricSeriesRow> rows = List.of(hour(D1, 1, "80"), hour(D1, 2, "320"));

        assertThat(MetricDailyAggregator.daily(rows, MetricAggType.MAX).points())
                .containsExactly(point(D1, "320"));
    }

    @Test
    @DisplayName("RATIO 型：必须回到分子分母重算 —— 对百分比求平均会算出另一个数")
    void ratioRebuildsFromNumeratorDenominator() {
        // 同一天两条记录：50%(1/2) 与 45%(90/200)。
        // 对百分比求平均 = 47.5%；按口径重算 = (1+90)/(2+200) = 91/202 = 45.0495%。
        // 两者不等，正是这个测试要锁住的差异（量小的时候平均法看起来"也差不多"，很难事后发现）。
        List<MetricSeriesRow> rows = List.of(
                ratio(D1, 1, "1", "2", "50.00"),
                ratio(D1, 2, "90", "200", "45.00"));

        MetricDailyAggregator.DailySeries series = MetricDailyAggregator.daily(rows, MetricAggType.RATIO);

        assertThat(series.points()).hasSize(1);
        assertThat(series.points().get(0).value())
                .isEqualByComparingTo(new BigDecimal("45.049505"))
                .isNotEqualByComparingTo(new BigDecimal("47.5"));
    }

    @Test
    @DisplayName("RATIO 型：分子分母缺失时跳过该日，绝不退化成取末值")
    void ratioSkipsDayWhenNumeratorMissing() {
        List<MetricSeriesRow> rows = List.of(
                ratio(D1, 1, "49", "100", "49.00"),
                new MetricSeriesRow(D1, LocalDateTime.of(D1, java.time.LocalTime.of(2, 0)),
                        new BigDecimal("51.00"), null, null));

        MetricDailyAggregator.DailySeries series = MetricDailyAggregator.daily(rows, MetricAggType.RATIO);

        assertThat(series.points()).isEmpty();
        assertThat(series.notes()).hasSize(1);
        assertThat(series.notes().get(0)).contains(D1.toString()).contains("跳过");
    }

    @Test
    @DisplayName("RATIO 型：分母合计为 0 时跳过该日，不能除出 Infinity")
    void ratioSkipsZeroDenominator() {
        List<MetricSeriesRow> rows = List.of(ratio(D1, 1, "0", "0", "0.00"));

        MetricDailyAggregator.DailySeries series = MetricDailyAggregator.daily(rows, MetricAggType.RATIO);

        assertThat(series.points()).isEmpty();
        assertThat(series.notes().get(0)).contains("分母合计为 0");
    }

    @Test
    @DisplayName("缺数据的业务日不补点：序列里只出现真的有值的日期")
    void missingDaysAreOmittedNotZeroFilled() {
        List<MetricSeriesRow> rows = List.of(hour(D1, 1, "100"), hour(D2, 1, "120"));

        MetricDailyAggregator.DailySeries series = MetricDailyAggregator.daily(rows, MetricAggType.SUM);

        assertThat(series.points()).extracting(IndicatorPointRsp::at)
                .containsExactly(D1.toString(), D2.toString());
    }

    @Test
    @DisplayName("agg_type 缺失时不猜：返回空序列并给出说明")
    void unknownAggTypeYieldsEmptySeriesWithNote() {
        MetricDailyAggregator.DailySeries series =
                MetricDailyAggregator.daily(List.of(hour(D1, 1, "100")), null);

        assertThat(series.points()).isEmpty();
        assertThat(series.notes().get(0)).contains("agg_type");
    }

    @Test
    @DisplayName("数值列为空的日子跳过并留痕，不写 0")
    void nullValuesAreSkippedWithNote() {
        List<MetricSeriesRow> rows = List.of(new MetricSeriesRow(D1,
                LocalDateTime.of(D1, java.time.LocalTime.of(1, 0)), null, null, null));

        MetricDailyAggregator.DailySeries series = MetricDailyAggregator.daily(rows, MetricAggType.SUM);

        assertThat(series.points()).isEmpty();
        assertThat(series.notes().get(0)).contains("没有数值型取值");
    }

    @Test
    @DisplayName("空输入返回空序列，不抛异常")
    void emptyInput() {
        assertThat(MetricDailyAggregator.daily(List.of(), MetricAggType.SUM).points()).isEmpty();
        assertThat(MetricDailyAggregator.daily(null, MetricAggType.SUM).points()).isEmpty();
    }

    private static MetricSeriesRow hour(LocalDate date, int hour, String value) {
        return new MetricSeriesRow(date, LocalDateTime.of(date, java.time.LocalTime.of(hour, 0)),
                new BigDecimal(value), null, null);
    }

    private static MetricSeriesRow ratio(LocalDate date, int hour, String numerator, String denominator,
                                        String valueNum) {
        return new MetricSeriesRow(date, LocalDateTime.of(date, java.time.LocalTime.of(hour, 0)),
                new BigDecimal(valueNum), new BigDecimal(numerator), new BigDecimal(denominator));
    }

    private static IndicatorPointRsp point(LocalDate date, String value) {
        return new IndicatorPointRsp(date.toString(), new BigDecimal(value));
    }
}

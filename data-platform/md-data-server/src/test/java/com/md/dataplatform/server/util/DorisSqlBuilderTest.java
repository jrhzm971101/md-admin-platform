package com.md.dataplatform.server.util;

import com.md.dataplatform.model.metric.Grain;
import org.junit.jupiter.api.Test;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.ZoneId;

import static org.assertj.core.api.Assertions.assertThat;

class DorisSqlBuilderTest {

    private static final ZoneId UGANDA = ZoneId.of("Africa/Kampala");
    private static final ZoneId GHANA = ZoneId.of("Africa/Accra");

    @Test
    void factQueryRequestsOneExtraRowToDetectTruncation() {
        String sql = DorisSqlBuilder.factQuery("MTN-Uganda", Grain.DAILY,
                LocalDateTime.of(2026, 9, 22, 7, 30), 90, UGANDA, null, 5000);

        // 少这个 +1，"只拿到一半"会被当成"就这么多"
        assertThat(sql).contains("LIMIT 5001");
    }

    @Test
    void factQueryAlwaysCarriesPartitionPruningRange() {
        String sql = DorisSqlBuilder.factQuery("MTN-Uganda", Grain.DAILY, null, 90, UGANDA, null, 100);

        LocalDate today = RegionTimeZones.today(UGANDA);
        assertThat(sql).contains("stat_date >= '" + today.minusDays(90) + "'");
        assertThat(sql).contains("stat_date <= '" + today + "'");
        assertThat(sql).contains("project_code = 'MTN-Uganda'");
        assertThat(sql).contains("grain = 'DAILY'");
    }

    @Test
    void factQueryOmitsWatermarkOnFirstLoad() {
        String firstLoad = DorisSqlBuilder.factQuery("MTN-Ghana", Grain.HOURLY, null, 30, GHANA, null, 100);
        String incremental = DorisSqlBuilder.factQuery("MTN-Ghana", Grain.HOURLY,
                LocalDateTime.of(2026, 9, 22, 7, 30), 30, GHANA, null, 100);

        assertThat(firstLoad).doesNotContain("etl_time >=");
        assertThat(incremental).contains("etl_time >= '2026-09-22 07:30:00'");
    }

    @Test
    void factQueryUsesGreaterOrEqualSoBoundaryRowsAreNotLost() {
        String sql = DorisSqlBuilder.factQuery("MTN-Ghana", Grain.DAILY,
                LocalDateTime.of(2026, 9, 22, 7, 30), 30, GHANA, null, 100);

        // '>=' 会重复拉边界行（upsert 幂等，无害）；'>' 则会在同一时刻多行时丢数据
        assertThat(sql).contains("etl_time >= ");
        assertThat(sql).doesNotContain("etl_time > '");
    }

    @Test
    void factQueryCanNarrowToASingleDay() {
        String sql = DorisSqlBuilder.factQuery("MTN-Uganda", Grain.DAILY,
                LocalDateTime.of(2026, 9, 22, 7, 30), 90, UGANDA, LocalDate.of(2026, 8, 1), 5000);

        assertThat(sql).contains("stat_date = '2026-08-01'");
    }

    @Test
    void batchQueryFiltersByProjectGrainAndRange() {
        String sql = DorisSqlBuilder.batchQuery("MTN-Ghana", Grain.DAILY,
                LocalDate.of(2026, 6, 24), LocalDate.of(2026, 9, 22), 5000);

        assertThat(sql).contains("ads.metric_etl_batch");
        assertThat(sql).contains("expected_metric_cnt");
        assertThat(sql).contains("project_code = 'MTN-Ghana'");
        assertThat(sql).contains("LIMIT 5001");
    }

    @Test
    void singleQuotesAreEscaped() {
        assertThat(DorisSqlBuilder.quote("O'Brien")).isEqualTo("'O''Brien'");
    }
}

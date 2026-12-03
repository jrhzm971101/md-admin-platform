package com.md.dataplatform.server.client;

import com.md.dataplatform.model.metric.Grain;
import com.md.dataplatform.model.metric.MetricFactRow;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.util.LinkedHashMap;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class MetricFactRowMapperTest {

    private static final ZoneId UGANDA = ZoneId.of("Africa/Kampala");
    private static final String PROJECT = "MTN-Uganda";

    private Map<String, Object> rawRow() {
        Map<String, Object> raw = new LinkedHashMap<>();
        raw.put("stat_date", "2026-09-22");
        raw.put("project_code", PROJECT);
        raw.put("metric_code", "reg_success_rate");
        raw.put("grain", "DAILY");
        raw.put("stat_time", "2026-09-22 00:00:00");
        raw.put("dim_channel", "ALL");
        raw.put("dim_customer_segment", "ALL");
        raw.put("value_num", 98.5);
        raw.put("numerator", 3152);
        raw.put("denominator", 3200);
        raw.put("etl_batch_id", "20260922_ug_daily_01");
        raw.put("calc_version", "v3");
        raw.put("etl_time", "2026-09-22 07:12:00");
        return raw;
    }

    @Test
    void mapsHappyPath() {
        MetricFactRow row = MetricFactRowMapper.fromDoris(rawRow(), PROJECT, UGANDA);

        assertThat(row.getStatDate()).isEqualTo(LocalDate.of(2026, 9, 22));
        assertThat(row.getMetricCode()).isEqualTo("reg_success_rate");
        assertThat(row.getGrain()).isEqualTo(Grain.DAILY);
        assertThat(row.getStatTime()).isEqualTo(LocalDateTime.of(2026, 9, 22, 0, 0));
        assertThat(row.getEtlTime()).isEqualTo(LocalDateTime.of(2026, 9, 22, 7, 12));
        assertThat(row.getValueNum()).isEqualByComparingTo("98.5");
        assertThat(row.getNumerator()).isEqualByComparingTo("3152");
        assertThat(row.getDenominator()).isEqualByComparingTo("3200");
    }

    @Test
    void unknownGrainIsRejectedRatherThanGuessed() {
        Map<String, Object> raw = rawRow();
        raw.put("grain", "MINUTELY");

        assertThatThrownBy(() -> MetricFactRowMapper.fromDoris(raw, PROJECT, UGANDA))
                .isInstanceOf(MagicPayloadException.class)
                .hasMessageContaining("未知粒度");
    }

    @Test
    void missingRequiredColumnIsRejected() {
        Map<String, Object> raw = rawRow();
        raw.remove("stat_time");

        assertThatThrownBy(() -> MetricFactRowMapper.fromDoris(raw, PROJECT, UGANDA))
                .isInstanceOf(MagicPayloadException.class)
                .hasMessageContaining("缺少必需列 stat_time");
    }

    @Test
    void rowFromAnotherProjectIsRejected() {
        Map<String, Object> raw = rawRow();
        raw.put("project_code", "MTN-Ghana");

        // 串站点比少数据更危险：值是对的，只是贴错了站点，事后几乎查不出来
        assertThatThrownBy(() -> MetricFactRowMapper.fromDoris(raw, PROJECT, UGANDA))
                .isInstanceOf(MagicPayloadException.class)
                .hasMessageContaining("不一致");
    }

    @Test
    void missingProjectCodeFallsBackToQueriedProject() {
        Map<String, Object> raw = rawRow();
        raw.remove("project_code");

        assertThat(MetricFactRowMapper.fromDoris(raw, PROJECT, UGANDA).getProjectCode()).isEqualTo(PROJECT);
    }

    @Test
    void blankDimensionsBecomeAllSentinel() {
        Map<String, Object> nullDims = rawRow();
        nullDims.put("dim_channel", null);
        nullDims.put("dim_customer_segment", "");

        MetricFactRow row = MetricFactRowMapper.fromDoris(nullDims, PROJECT, UGANDA);

        // 'ALL' = 未下钻；空值/空串混进来会让"全量"和"缺数据"看起来一样
        assertThat(row.getDimChannel()).isEqualTo("ALL");
        assertThat(row.getDimCustomerSegment()).isEqualTo("ALL");
    }

    @Test
    void missingValuesStayNullInsteadOfBecomingZero() {
        Map<String, Object> raw = rawRow();
        raw.put("value_num", null);
        raw.put("numerator", null);
        raw.put("denominator", null);

        MetricFactRow row = MetricFactRowMapper.fromDoris(raw, PROJECT, UGANDA);

        // 缺失 ≠ 0：补 0 会让 0 < 90% 立刻打出假 P0 告警
        assertThat(row.getValueNum()).isNull();
        assertThat(row.getNumerator()).isNull();
        assertThat(row.getDenominator()).isNull();
    }

    @Test
    void numericStringsAreAcceptedAndScaledToSixDecimals() {
        Map<String, Object> raw = rawRow();
        raw.put("value_num", "98.1234567891");

        assertThat(MetricFactRowMapper.fromDoris(raw, PROJECT, UGANDA).getValueNum())
                .isEqualTo(new BigDecimal("98.123457"));
    }

    @Test
    void dateOnlyStatTimeMeansMidnight() {
        Map<String, Object> raw = rawRow();
        raw.put("stat_time", "2026-09-22");

        assertThat(MetricFactRowMapper.fromDoris(raw, PROJECT, UGANDA).getStatTime())
                .isEqualTo(LocalDateTime.of(2026, 9, 22, 0, 0));
    }

    @Test
    void offsetTimestampIsNormalisedToRegionWallClock() {
        Map<String, Object> raw = rawRow();
        raw.put("stat_time", "2026-09-22T00:00:00+03:00");

        // 带偏移时按绝对时刻换算成区域墙上时间，结果仍是本地的 00:00
        assertThat(MetricFactRowMapper.fromDoris(raw, PROJECT, UGANDA).getStatTime())
                .isEqualTo(LocalDateTime.of(2026, 9, 22, 0, 0));
    }

    @Test
    void unparseableStatTimeIsRejected() {
        Map<String, Object> raw = rawRow();
        raw.put("stat_time", "not-a-time");

        assertThatThrownBy(() -> MetricFactRowMapper.fromDoris(raw, PROJECT, UGANDA))
                .isInstanceOf(MagicPayloadException.class)
                .hasMessageContaining("无法解析为时间");
    }

    @Test
    void nullEtlTimeIsAllowedBecauseItIsOnlyProvenance() {
        Map<String, Object> raw = rawRow();
        raw.put("etl_time", null);

        assertThat(MetricFactRowMapper.fromDoris(raw, PROJECT, UGANDA).getEtlTime()).isNull();
    }

    @Test
    void businessKeyMatchesTheSevenColumnUniqueKey() {
        MetricFactRow row = MetricFactRowMapper.fromDoris(rawRow(), PROJECT, UGANDA);

        assertThat(row.businessKey())
                .isEqualTo("2026-09-22|MTN-Uganda|reg_success_rate|DAILY|2026-09-22T00:00|ALL|ALL");
    }
}

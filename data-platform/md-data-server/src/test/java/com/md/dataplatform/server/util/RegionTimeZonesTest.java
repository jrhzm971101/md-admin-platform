package com.md.dataplatform.server.util;

import org.junit.jupiter.api.Test;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

class RegionTimeZonesTest {

    private static final ZoneId UGANDA = ZoneId.of("Africa/Kampala");
    private static final ZoneId GHANA = ZoneId.of("Africa/Accra");

    @Test
    void kampalaIsThreeHoursAheadOfUtc() {
        LocalDateTime local = LocalDateTime.of(2026, 9, 22, 8, 0);

        assertThat(RegionTimeZones.toUtc(local, UGANDA)).isEqualTo(LocalDateTime.of(2026, 9, 22, 5, 0));
    }

    @Test
    void accraIsUtc() {
        LocalDateTime local = LocalDateTime.of(2026, 9, 22, 8, 0);

        assertThat(RegionTimeZones.toUtc(local, GHANA)).isEqualTo(local);
    }

    @Test
    void utcConversionOfNullIsNull() {
        assertThat(RegionTimeZones.toUtc(null, UGANDA)).isNull();
    }

    @Test
    void businessDayBoundaryFollowsRegionNotUtc() {
        // Uganda 的 09-22 00:30 在 UTC 还是 09-21 21:30：
        // 两者的"业务日"不同，这正是不能用 UTC 切业务日的原因。
        LocalDateTime justAfterMidnight = LocalDateTime.of(2026, 9, 22, 0, 30);

        LocalDateTime utc = RegionTimeZones.toUtc(justAfterMidnight, UGANDA);

        assertThat(utc.toLocalDate()).isEqualTo(LocalDate.of(2026, 9, 21));
    }

    @Test
    void isoOffsetStringCarriesExplicitOffset() {
        // 不带偏移的时间串会被 ES 静默当成 UTC —— 必须带偏移
        assertThat(RegionTimeZones.toIsoOffsetString(LocalDateTime.of(2026, 9, 22, 0, 0), UGANDA))
                .isEqualTo("2026-09-22T00:00:00+03:00");
    }

    @Test
    void isoOffsetStringForUtcZoneIsStillUnambiguous() {
        assertThat(RegionTimeZones.toIsoOffsetString(LocalDateTime.of(2026, 9, 22, 0, 0), GHANA))
                .isIn("2026-09-22T00:00:00Z", "2026-09-22T00:00:00+00:00");
    }

    @Test
    void recentDaysIsInclusiveAndOrdered() {
        List<LocalDate> days = RegionTimeZones.recentDays(UGANDA, 3);

        LocalDate today = RegionTimeZones.today(UGANDA);
        assertThat(days).hasSize(4);
        assertThat(days).isSorted();
        assertThat(days.get(0)).isEqualTo(today.minusDays(3));
        assertThat(days.get(days.size() - 1)).isEqualTo(today);
    }

    @Test
    void recentDaysWithZeroLookbackIsJustToday() {
        assertThat(RegionTimeZones.recentDays(GHANA, 0))
                .containsExactly(RegionTimeZones.today(GHANA));
    }
}

package com.md.dataplatform.model.metric;

import org.junit.jupiter.api.Test;

import java.time.LocalDateTime;

import static org.assertj.core.api.Assertions.assertThat;

class MetricSyncCursorTest {

    private static final LocalDateTime WATERMARK = LocalDateTime.of(2026, 9, 22, 7, 30);

    private MetricSyncCursor cursorAt(LocalDateTime watermark) {
        MetricSyncCursor cursor = new MetricSyncCursor();
        cursor.setProjectCode("MTN-Uganda");
        cursor.setGrain(Grain.DAILY);
        cursor.setTarget(SyncTarget.DORIS_TO_MYSQL);
        cursor.setCursorTime(watermark);
        cursor.setConsecutiveFailures(0);
        return cursor;
    }

    @Test
    void failureNeverAdvancesWatermark() {
        MetricSyncCursor cursor = cursorAt(WATERMARK);

        cursor.markFailed("FAILED", "connection reset", LocalDateTime.of(2026, 9, 22, 7, 31));

        // 失败时推进水位 = 这批没拉到的行永远不会被再拉一次（而且是安静地永不）
        assertThat(cursor.getCursorTime()).isEqualTo(WATERMARK);
        assertThat(cursor.getLastStatus()).isEqualTo("FAILED");
        assertThat(cursor.getConsecutiveFailures()).isEqualTo(1);
    }

    @Test
    void successAdvancesWatermark() {
        MetricSyncCursor cursor = cursorAt(WATERMARK);

        cursor.markSuccess(WATERMARK.plusMinutes(5), 120, LocalDateTime.of(2026, 9, 22, 7, 35));

        assertThat(cursor.getCursorTime()).isEqualTo(WATERMARK.plusMinutes(5));
        assertThat(cursor.getLastStatus()).isEqualTo("SUCCESS");
        assertThat(cursor.getLastRowCount()).isEqualTo(120);
    }

    @Test
    void successNeverRegressesWatermark() {
        MetricSyncCursor cursor = cursorAt(WATERMARK);

        // 上游把 etl_time 回填成更早的时间（例如补数时手滑写了历史时刻）时，
        // 水位只能前进不能后退 —— 否则会反复重扫同一段区间。
        cursor.markSuccess(WATERMARK.minusHours(3), 10, LocalDateTime.of(2026, 9, 22, 7, 35));

        assertThat(cursor.getCursorTime()).isEqualTo(WATERMARK);
    }

    @Test
    void successWithNullWatermarkKeepsPreviousValue() {
        MetricSyncCursor cursor = cursorAt(WATERMARK);

        cursor.markSuccess(null, 0, LocalDateTime.of(2026, 9, 22, 7, 35));

        assertThat(cursor.getCursorTime()).isEqualTo(WATERMARK);
        assertThat(cursor.getLastStatus()).isEqualTo("SUCCESS");
    }

    @Test
    void consecutiveFailuresAccumulateThenResetOnSuccess() {
        MetricSyncCursor cursor = cursorAt(WATERMARK);
        cursor.markFailed("FAILED", "boom", LocalDateTime.now());
        cursor.markFailed("FAILED", "boom", LocalDateTime.now());
        assertThat(cursor.getConsecutiveFailures()).isEqualTo(2);

        cursor.markSuccess(WATERMARK, 1, LocalDateTime.now());

        assertThat(cursor.getConsecutiveFailures()).isZero();
        assertThat(cursor.getLastError()).isNull();
    }

    @Test
    void errorMessageIsTruncatedToFitColumn() {
        MetricSyncCursor cursor = cursorAt(WATERMARK);

        cursor.markFailed("FAILED", "x".repeat(2000), LocalDateTime.now());

        assertThat(cursor.getLastError()).hasSize(512);
    }
}

package com.md.dataplatform.model.metric;

import org.junit.jupiter.api.Test;

import java.time.LocalDate;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * 到齐闸门的决策矩阵。
 *
 * <p>这些断言保护的是同一条铁律：**取不到数 ≠ 值是 0**。
 * 闸门只要放松一格，告警就会拿缺失值去比阈值（0 &lt; 90% 立刻打出一堆假 P0）。
 */
class MetricDayCoverageTest {

    private MetricDayCoverage coverage(int localCnt, String upstreamStatus, Integer expected) {
        MetricDayCoverage coverage = new MetricDayCoverage();
        coverage.setProjectCode("MTN-Uganda");
        coverage.setGrain(Grain.DAILY);
        coverage.setStatDate(LocalDate.of(2026, 9, 22));
        coverage.setLocalCnt(localCnt);
        coverage.setUpstreamStatus(upstreamStatus);
        coverage.setExpectedCnt(expected);
        return coverage;
    }

    @Test
    void readyWhenUpstreamSucceededAndCountsMatch() {
        MetricDayCoverage coverage = coverage(49, "SUCCESS", 49);

        coverage.recompute();

        assertThat(coverage.isReady()).isTrue();
        assertThat(coverage.getNotReadyReason()).isNull();
    }

    @Test
    void notReadyWhenNothingLoadedLocally() {
        MetricDayCoverage coverage = coverage(0, "SUCCESS", 49);

        coverage.recompute();

        assertThat(coverage.isReady()).isFalse();
        assertThat(coverage.getNotReadyReason()).isEqualTo(MetricDayCoverage.REASON_NOT_YET_LOADED);
    }

    @Test
    void notReadyWhileUpstreamStillRunning() {
        MetricDayCoverage coverage = coverage(49, "RUNNING", 49);

        coverage.recompute();

        assertThat(coverage.isReady()).isFalse();
        assertThat(coverage.getNotReadyReason()).isEqualTo(MetricDayCoverage.REASON_UPSTREAM_PENDING);
    }

    @Test
    void notReadyWhenUpstreamReportedFailure() {
        MetricDayCoverage coverage = coverage(40, "FAILED", 49);

        coverage.recompute();

        assertThat(coverage.isReady()).isFalse();
        assertThat(coverage.getNotReadyReason()).isEqualTo(MetricDayCoverage.REASON_UPSTREAM_FAILED);
    }

    @Test
    void partialIsTreatedAsFailureNotAsPending() {
        MetricDayCoverage coverage = coverage(40, "PARTIAL", 49);

        coverage.recompute();

        assertThat(coverage.getNotReadyReason()).isEqualTo(MetricDayCoverage.REASON_UPSTREAM_FAILED);
    }

    @Test
    void notReadyWhenUpstreamSaysSuccessButLocalIsShort() {
        // 最危险的一种：上游说齐了，我们却只拉到一半（截断、映射丢行）。
        // 只看上游状态是发现不了的，必须两边都对。
        MetricDayCoverage coverage = coverage(20, "SUCCESS", 49);

        coverage.recompute();

        assertThat(coverage.isReady()).isFalse();
        assertThat(coverage.getNotReadyReason()).isEqualTo(MetricDayCoverage.REASON_COUNT_SHORT);
    }

    @Test
    void truncationBeatsEveryOtherReason() {
        // 截断是"我们自己的拉取出了问题"，比"上游没跑完"更值得优先暴露
        MetricDayCoverage coverage = coverage(20, "RUNNING", 49);
        coverage.setFetchTruncated(true);

        coverage.recompute();

        assertThat(coverage.isReady()).isFalse();
        assertThat(coverage.getNotReadyReason()).isEqualTo(MetricDayCoverage.REASON_TRUNCATED);
    }

    @Test
    void missingLocalDataBeatsUpstreamFailureAsTheReportedReason() {
        // 一行都没有时，"本地没数据"是更直接、更可操作的描述；
        // 顺序固定下来，避免不同调用方看到不同的原因文案。
        MetricDayCoverage coverage = coverage(0, "FAILED", 49);

        coverage.recompute();

        assertThat(coverage.getNotReadyReason()).isEqualTo(MetricDayCoverage.REASON_NOT_YET_LOADED);
    }

    @Test
    void readyWhenUpstreamSucceededAndExpectedCountUnknown() {
        // 上游没给 expected_metric_cnt 时不阻塞（我们无法证明它不齐），
        // 但 local_cnt 必须 &gt; 0，否则就是上一档的 NOT_YET_LOADED。
        MetricDayCoverage coverage = coverage(49, "SUCCESS", null);

        coverage.recompute();

        assertThat(coverage.isReady()).isTrue();
    }

    @Test
    void recomputeFillsCheckedAt() {
        MetricDayCoverage coverage = coverage(49, "SUCCESS", 49);

        coverage.recompute();

        assertThat(coverage.getCheckedAt()).isNotNull();
    }
}

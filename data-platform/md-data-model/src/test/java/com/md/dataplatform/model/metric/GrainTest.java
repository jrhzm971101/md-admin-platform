package com.md.dataplatform.model.metric;

import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

class GrainTest {

    @Test
    void parsesKnownGrainsIgnoringCaseAndSpace() {
        assertThat(Grain.parse("DAILY")).isEqualTo(Grain.DAILY);
        assertThat(Grain.parse(" daily ")).isEqualTo(Grain.DAILY);
        assertThat(Grain.parse("Hourly")).isEqualTo(Grain.HOURLY);
        assertThat(Grain.parse("REALTIME")).isEqualTo(Grain.REALTIME);
    }

    @Test
    void returnsNullForUnknownGrainInsteadOfFallingBackToDaily() {
        // 未知粒度必须显式失败：兜底成 DAILY 会让一条实时指标按日粒度去评估，
        // 而且"看起来是合法的" —— 这正是最难查的一类错数。
        assertThat(Grain.parse("MINUTELY")).isNull();
        assertThat(Grain.parse("")).isNull();
        assertThat(Grain.parse(null)).isNull();
    }
}

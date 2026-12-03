package com.md.dataplatform.server.util;

import com.md.dataplatform.model.metric.Grain;
import com.md.dataplatform.model.metric.IndicatorKind;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * 推导规则测试。这里每一条都是「平台替用户猜的东西」，
 * 猜错会直接落成脏数据或脏契约键，所以逐条固定。
 */
class IndicatorRulesTest {

    @Test
    @DisplayName("指标编码取口径 SQL 路径的文件名，去掉 .sql")
    void deriveFromSqlPath() {
        assertThat(IndicatorRules.deriveMetricCode("etl/ug/reg_success_rate.sql"))
                .isEqualTo("reg_success_rate");
        assertThat(IndicatorRules.deriveMetricCode("etl/gh/dpd30_rate.SQL"))
                .isEqualTo("dpd30_rate");
        assertThat(IndicatorRules.deriveMetricCode("etl\\ug\\repay_rate.sql"))
                .isEqualTo("repay_rate");
        assertThat(IndicatorRules.deriveMetricCode("credit_pass_rate.sql"))
                .isEqualTo("credit_pass_rate");
    }

    @Test
    @DisplayName("推不出编码时返回 null，由调用方报错 —— 绝不兜底生成一个假编码")
    void returnsNullWhenNotDerivable() {
        assertThat(IndicatorRules.deriveMetricCode(null)).isNull();
        assertThat(IndicatorRules.deriveMetricCode("")).isNull();
        // 只给了目录：新建表单的默认值就长这样，必须能识别出来并报错
        assertThat(IndicatorRules.deriveMetricCode("etl/ug/")).isNull();
        // 大写、中文、连字符都不允许：metric_code 要和远端 Doris 的取值逐字符对齐
        assertThat(IndicatorRules.deriveMetricCode("etl/ug/Reg_Success.sql")).isNull();
        assertThat(IndicatorRules.deriveMetricCode("etl/ug/注册成功率.sql")).isNull();
        assertThat(IndicatorRules.deriveMetricCode("etl/ug/reg-success.sql")).isNull();
        // 数字开头
        assertThat(IndicatorRules.deriveMetricCode("etl/ug/1st_loan.sql")).isNull();
    }

    @Test
    @DisplayName("频率文案与 mock / 大数据团队的约定一致")
    void freqText() {
        assertThat(IndicatorRules.freqTextOf(Grain.DAILY)).isEqualTo("每日08:00");
        assertThat(IndicatorRules.freqTextOf(Grain.HOURLY)).isEqualTo("每小时");
        assertThat(IndicatorRules.freqTextOf(Grain.REALTIME)).isEqualTo("实时");
        assertThat(IndicatorRules.freqTextOf(null)).isNull();
    }

    @Test
    @DisplayName("小数位：状态型 4，比率型 2，其余整数 0")
    void scale() {
        assertThat(IndicatorRules.scaleOf(IndicatorKind.STATE, "")).isEqualTo(4);
        assertThat(IndicatorRules.scaleOf(IndicatorKind.NUMERIC, "%")).isEqualTo(2);
        assertThat(IndicatorRules.scaleOf(IndicatorKind.NUMERIC, "‰")).isEqualTo(2);
        assertThat(IndicatorRules.scaleOf(IndicatorKind.STATISTICAL, "元")).isEqualTo(0);
        assertThat(IndicatorRules.scaleOf(IndicatorKind.NUMERIC, null)).isEqualTo(0);
    }

    @Test
    @DisplayName("单位归一：null 与空白都变成空串，页面不会渲染出 'null'")
    void normalizeUnit() {
        assertThat(IndicatorRules.normalizeUnit(null)).isEmpty();
        assertThat(IndicatorRules.normalizeUnit("  ")).isEmpty();
        assertThat(IndicatorRules.normalizeUnit(" % ")).isEqualTo("%");
    }
}

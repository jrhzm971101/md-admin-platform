package com.md.dataplatform.server.util;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * 站点作用域解析测试。
 *
 * <p>核心断言只有一条：两个来源不一致时必须拒绝。
 * 「以某一个为准」在这里等于静默把指标写到另一个站点上。
 */
class ProjectScopeTest {

    @Test
    @DisplayName("两处一致时返回该站点")
    void bothPresentAndEqual() {
        assertThat(ProjectScope.resolve("MTN-Uganda", "MTN-Uganda")).isEqualTo("MTN-Uganda");
    }

    @Test
    @DisplayName("只有一处时以它为准，两侧空白视为未提供")
    void fallsBackToTheOnlySource() {
        assertThat(ProjectScope.resolve("MTN-Ghana", null)).isEqualTo("MTN-Ghana");
        assertThat(ProjectScope.resolve(null, "MTN-Ghana")).isEqualTo("MTN-Ghana");
        assertThat(ProjectScope.resolve("  ", "MTN-Ghana")).isEqualTo("MTN-Ghana");
        assertThat(ProjectScope.resolve("MTN-Ghana", "   ")).isEqualTo("MTN-Ghana");
    }

    @Test
    @DisplayName("两处不一致直接拒绝，不猜哪个是对的")
    void mismatchIsRejected() {
        assertThatThrownBy(() -> ProjectScope.resolve("MTN-Uganda", "MTN-Ghana"))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("站点标识不一致")
                .hasMessageContaining("MTN-Uganda")
                .hasMessageContaining("MTN-Ghana");
    }

    @Test
    @DisplayName("两处都没有返回 null，由服务层报 400")
    void bothMissing() {
        assertThat(ProjectScope.resolve(null, null)).isNull();
        assertThat(ProjectScope.resolve("  ", "\t")).isNull();
    }
}

package com.md.dataplatform.server.client;

import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * 返回体解析。这一层的核心职责是"**分不清就必须报错**"：
 * 把"结构变了"当成"没有数据"，同步会安静地停止推进而没有任何告警。
 */
class MagicResponseParserTest {

    @Test
    void parsesTripleWrappedEnvelope() {
        String body = "{\"code\":1,\"message\":\"success\",\"data\":{\"data\":{\"list\":["
                + "{\"metric_code\":\"reg_success_rate\",\"value_num\":98.5}]}}}";

        MagicQueryResult result = MagicResponseParser.parse(body);

        assertThat(result.rows()).hasSize(1);
        assertThat(result.rows().get(0)).containsEntry("metric_code", "reg_success_rate");
        assertThat(result.rows().get(0)).containsEntry("value_num", 98.5);
    }

    @Test
    void parsesDoubleWrappedEnvelope() {
        String body = "{\"data\":{\"list\":[{\"a\":1}]}}";

        assertThat(MagicResponseParser.parse(body).rows()).hasSize(1);
    }

    @Test
    void parsesBareArrayUnderData() {
        String body = "{\"data\":[{\"a\":1},{\"a\":2}]}";

        assertThat(MagicResponseParser.parse(body).rows()).hasSize(2);
    }

    @Test
    void parsesEmptyListAsZeroRowsNotAsError() {
        String body = "{\"code\":1,\"data\":{\"data\":{\"list\":[]}}}";

        assertThat(MagicResponseParser.parse(body).rows()).isEmpty();
    }

    @Test
    void throwsWhenNoArrayAnywhere() {
        // 上游报错时返回体里没有数组：必须抛，不能返回空列表
        String body = "{\"code\":0,\"message\":\"Table 'ads.metric_fact' doesn't exist\"}";

        assertThatThrownBy(() -> MagicResponseParser.parse(body))
                .isInstanceOf(MagicPayloadException.class)
                .hasMessageContaining("找不到数据数组")
                .hasMessageContaining("doesn't exist");
    }

    @Test
    void throwsOnInvalidJson() {
        assertThatThrownBy(() -> MagicResponseParser.parse("<html>502 Bad Gateway</html>"))
                .isInstanceOf(MagicPayloadException.class)
                .hasMessageContaining("不是合法 JSON");
    }

    @Test
    void throwsOnBlankBody() {
        assertThatThrownBy(() -> MagicResponseParser.parse("   "))
                .isInstanceOf(MagicPayloadException.class);
        assertThatThrownBy(() -> MagicResponseParser.parse(null))
                .isInstanceOf(MagicPayloadException.class);
    }

    @Test
    void readsDeclaredTotal() {
        String body = "{\"data\":{\"list\":[{\"a\":1}],\"total\":42}}";

        MagicQueryResult result = MagicResponseParser.parse(body);

        assertThat(result.declaredTotal()).isEqualTo(42);
    }

    @Test
    void truncatedWhenDeclaredTotalExceedsReturnedRows() {
        String body = "{\"data\":{\"list\":[{\"a\":1}],\"total\":42}}";

        // 上游自报 42 行却只返回 1 行 = 最强截断信号
        assertThat(MagicResponseParser.parse(body).truncated(5000)).isTrue();
    }

    @Test
    void truncatedWhenMoreRowsThanRequested() {
        String body = "{\"data\":{\"list\":[{\"a\":1},{\"a\":2},{\"a\":3}]}}";

        // 请求了 limit+1=3 行，真拿到 3 行 → 还有更多
        assertThat(MagicResponseParser.parse(body).truncated(2)).isTrue();
        assertThat(MagicResponseParser.parse(body).truncated(3)).isFalse();
    }

    @Test
    void notTruncatedWhenDeclaredTotalMatches() {
        String body = "{\"data\":{\"list\":[{\"a\":1}],\"total\":1}}";

        assertThat(MagicResponseParser.parse(body).truncated(5000)).isFalse();
    }
}

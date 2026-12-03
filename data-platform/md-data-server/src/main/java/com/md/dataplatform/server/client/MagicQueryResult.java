package com.md.dataplatform.server.client;

import java.util.List;
import java.util.Map;

/**
 * 一次 Magic API 查询的结果。
 *
 * @param rows          数据行（列名 → 值）
 * @param declaredTotal 上游自报的总行数（{@code total} 字段），拿不到时为 null
 * @param bodyPrefix    原始返回体前缀，仅用于出错时留证
 */
public record MagicQueryResult(List<Map<String, Object>> rows, Integer declaredTotal, String bodyPrefix) {

    /**
     * 是否可能被截断。两个独立信号，任一命中都要按"数据不完整"处理：
     *
     * <ol>
     *   <li>上游自报的总行数比我们实际拿到的多（最强信号）；</li>
     *   <li>我们请求了 {@code limit+1} 行，结果真的拿到了 {@code limit+1} 行 —— 说明还有更多。</li>
     * </ol>
     */
    public boolean truncated(int limit) {
        if (declaredTotal != null && declaredTotal > rows.size()) {
            return true;
        }
        return rows.size() > limit;
    }
}

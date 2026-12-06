package com.md.agentplatform.model.overview.response;

import lombok.Getter;
import lombok.Setter;

import java.util.List;

/**
 * 概览页的聚合行模型 —— 字段跟着 {@link OverviewMapper} 的 SQL 走。
 *
 * <h2>为什么这些行模型与输出模型分开</h2>
 * 这一层是"SQL 的产物"，输出模型是"页面的形状"：
 * <ul>
 *   <li>{@link RunStatsRow} 里的终态计数与页面字段一一对应，但 SQL 还要兼容历史
 *       {@code DONE / ERROR} 状态；</li>
 *   <li>{@link RunDurationRow} 每行是"一次执行的耗时"，而页面要的是"平均/P95/最慢的那一个" ——
 *       那是聚合，不是映射。</li>
 * </ul>
 * 混在一起，就得在行模型上挂一批计算字段，让"从库里读出来的东西"和"算出来的东西"混为一谈。
 */
public final class OverviewRows {

    private OverviewRows() {
    }

    /** 时间窗内的执行统计（{@code md_agent_run} 的聚合）。 */
    @Getter
    @Setter
    public static class RunStatsRow {
        private long runs;
        /** SUCCESS（兼容历史 DONE）的次数。 */
        private long success;
        private long failed;
        private long cancelled;
        private long timedOut;
        private long rejected;
        private long running;
        /** 输入 + 输出 token 合计。 */
        private long tokens;
        /** 输入 token 合计 —— 缓存命中率的分母。 */
        private long inputTokens;
        private long cachedTokens;
    }

    /** 一次执行的 agent 与耗时。 */
    @Getter
    @Setter
    public static class RunDurationRow {
        private String agentName;
        private long durationMs;
    }

    /** 一个 agent 在时间窗内的失败次数。 */
    @Getter
    @Setter
    public static class RunFailureRow {
        private String agentName;
        private long failed;
    }

    /** 便捷：把 agent 名列表收成集合，避免每处都写 {@code new HashSet<>(...)}。 */
    public static java.util.Set<String> toSet(List<String> values) {
        return values == null ? java.util.Set.of() : new java.util.HashSet<>(values);
    }
}

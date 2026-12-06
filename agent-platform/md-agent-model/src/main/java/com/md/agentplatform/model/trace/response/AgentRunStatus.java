package com.md.agentplatform.model.trace.response;

import com.md.agentplatform.model.trace.model.AgentTraceOutcome;

/**
 * run 状态的两层词表与翻译 —— 后端词表（{@code RUNNING / SUCCESS / FAILED / ...}）→
 * 前端闭集与状态色。
 *
 * <h2>为什么单独一个类</h2>
 * 做这层翻译的现在有两处：执行链路列表（{@link TraceRunSummary}）与会话详情的执行时间线
 * （{@code server.session} 包）。各写一份 {@code switch} 的后果是"同一次失败在两个页面上
 * 显示成两种颜色"，而且第一处改了第二处不会跟着改 —— 这种漂移没有编译期信号，
 * 只能靠"同一个词表只有一个出口"来避免。
 *
 * <p>两个方法都是纯函数、无状态，所以是静态工具类而不是 Bean：没有依赖可注入，
 * 包一层 Spring 只是让调用方多一次查找。
 */
public final class AgentRunStatus {

    private AgentRunStatus() {}

    /**
     * 后端状态 → 前端闭集。
     *
     * <p>无法识别的历史值按失败处理而不是抛错：状态列是 VARCHAR，脏数据不能把整页打挂；
     * 同时也不能把未知值显示成“运行中”，否则它会永久污染活跃任务。
     */
    public static String wire(String status) {
        return switch (outcome(status)) {
            case RUNNING -> "running";
            case SUCCESS -> "success";
            case FAILED -> "failed";
            case CANCELLED -> "cancelled";
            case TIMEOUT -> "timeout";
            case REJECTED -> "rejected";
        };
    }

    /** 后端状态 → 状态色，取值即 {@link AgentRunEvent} 上的 STATUS_* 常量。 */
    public static String tone(String status) {
        return switch (outcome(status)) {
            case RUNNING -> AgentRunEvent.STATUS_RUN;
            case SUCCESS -> AgentRunEvent.STATUS_OK;
            case CANCELLED -> AgentRunEvent.STATUS_WAIT;
            case FAILED, TIMEOUT, REJECTED -> AgentRunEvent.STATUS_ERR;
        };
    }

    private static AgentTraceOutcome outcome(String status) {
        try {
            return AgentTraceOutcome.parse(status);
        } catch (IllegalArgumentException ignored) {
            return AgentTraceOutcome.FAILED;
        }
    }
}

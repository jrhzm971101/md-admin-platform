package com.md.agentplatform.model.trace.model;

import java.util.Locale;

/**
 * 一次 Agent run 的最终结果。
 *
 * <p>历史数据里使用 {@code DONE / ERROR}，这里继续兼容读取，但新写入统一为
 * {@code SUCCESS / FAILED / CANCELLED / TIMEOUT / REJECTED}。状态只描述执行结果，
 * 具体失败原因由 {@link AgentTraceErrorCode} 给出。
 */
public enum AgentTraceOutcome {

    RUNNING,
    SUCCESS,
    FAILED,
    CANCELLED,
    TIMEOUT,
    REJECTED;

    public boolean terminal() {
        return this != RUNNING;
    }

    public boolean successful() {
        return this == SUCCESS;
    }

    public boolean failed() {
        return this == FAILED || this == TIMEOUT || this == REJECTED;
    }

    /**
     * 解析当前词表，同时兼容旧版 {@code DONE / ERROR}。
     *
     * @throws IllegalArgumentException 状态为空或不在词表中
     */
    public static AgentTraceOutcome parse(String raw) {
        if (raw == null || raw.isBlank()) {
            throw new IllegalArgumentException("run 状态不能为空");
        }
        String normalized = raw.trim().toUpperCase(Locale.ROOT);
        return switch (normalized) {
            case "DONE" -> SUCCESS;
            case "ERROR" -> FAILED;
            default -> valueOf(normalized);
        };
    }

    /**
     * 读取数据库时使用：未知历史值不能让整条链路查询失败。
     *
     * <p>无法识别的值按失败处理，而不是显示成“运行中”；否则陈旧或脏数据会永久留在
     * 活跃列表里，进一步污染成功率统计。
     */
    public static String normalizeStored(String raw) {
        try {
            return parse(raw).name();
        } catch (IllegalArgumentException ignored) {
            return FAILED.name();
        }
    }
}

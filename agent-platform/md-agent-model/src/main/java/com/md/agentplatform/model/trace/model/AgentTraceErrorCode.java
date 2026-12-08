package com.md.agentplatform.model.trace.model;

/**
 * run 级稳定错误码。
 *
 * <p>错误码用于指标、告警和趋势分析；{@code error} 字段仍保留人类可读的异常摘要。
 * 不要把异常原文直接当作错误码，否则供应商文案一变，统计口径就会漂移。
 */
public enum AgentTraceErrorCode {

    USER_CANCELLED,
    RUN_TIMEOUT,
    RATE_LIMITED,
    QUOTA_EXCEEDED,
    CONTEXT_OVERFLOW,
    MODEL_TIMEOUT,
    TOOL_TIMEOUT,
    SANDBOX_TIMEOUT,
    SANDBOX_ERROR,
    MCP_ERROR,
    CHANNEL_ERROR,
    INTERNAL_ERROR
}

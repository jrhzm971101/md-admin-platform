package com.md.agentplatform.model.agent.response;

/**
 * 下拉与命令面板使用的轻量 Agent 投影。
 *
 * <p>不携带引用清单、版本和运行配置，避免选择器为了几个显示字段加载完整 Agent 行束。
 */
public record AgentOptionView(
        String agentName,
        String displayName,
        String agentType,
        String description,
        boolean loaded) {
}

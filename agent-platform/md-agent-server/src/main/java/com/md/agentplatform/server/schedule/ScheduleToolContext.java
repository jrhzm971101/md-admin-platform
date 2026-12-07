package com.md.agentplatform.server.schedule;

/**
 * 注入给 {@code @Tool} 的调用上下文。
 *
 * <p>LLM 不接触这两个字段。agentName 由 AgentManager 在调用入口写入，
 * actor 来自当前 RuntimeContext 的用户身份，防止模型伪造任务归属。
 */
public record ScheduleToolContext(String agentName, String actor) {
}

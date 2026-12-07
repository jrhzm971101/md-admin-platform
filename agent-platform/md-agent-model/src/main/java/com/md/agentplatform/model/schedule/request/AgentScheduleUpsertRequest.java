package com.md.agentplatform.model.schedule.request;

/**
 * 定时任务创建/编辑请求。
 *
 * <p>时间字段统一使用毫秒；Cron 和时区由后端校验并计算下一次触发时间。
 */
public record AgentScheduleUpsertRequest(
        String displayName,
        String description,
        String agentName,
        String promptKey,
        String taskText,
        String scheduleMode,
        String cronExpression,
        Long fixedRateMs,
        Long fixedDelayMs,
        Long initialDelayMs,
        String zoneId,
        String misfirePolicy,
        String concurrencyPolicy,
        String sessionPolicy,
        Long runTimeoutMs) {
}

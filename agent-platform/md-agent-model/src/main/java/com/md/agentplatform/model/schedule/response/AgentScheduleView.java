package com.md.agentplatform.model.schedule.response;

import com.md.agentplatform.model.schedule.entity.AgentScheduleEntity;

/** 页面列表和详情共用的任务视图。 */
public record AgentScheduleView(
        String scheduleKey,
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
        Long runTimeoutMs,
        String state,
        String syncError,
        Long nextFireAtMs,
        Long lastRunAtMs,
        String lastRunStatus,
        String lastScheduleRunId,
        String createdBy,
        String updatedBy,
        Long createdAtMs,
        Long updatedAtMs) {

    public static AgentScheduleView of(AgentScheduleEntity e) {
        return new AgentScheduleView(
                e.getScheduleKey(),
                e.getDisplayName(),
                e.getDescription(),
                e.getAgentName(),
                e.getPromptKey(),
                e.getTaskText(),
                e.getScheduleMode(),
                e.getCronExpression(),
                e.getFixedRateMs(),
                e.getFixedDelayMs(),
                e.getInitialDelayMs(),
                e.getZoneId(),
                e.getMisfirePolicy(),
                e.getConcurrencyPolicy(),
                e.getSessionPolicy(),
                e.getRunTimeoutMs(),
                e.getState(),
                e.getSyncError(),
                e.getNextFireAtMs(),
                e.getLastRunAtMs(),
                e.getLastRunStatus(),
                e.getLastScheduleRunId(),
                e.getCreatedBy(),
                e.getUpdatedBy(),
                e.getCreatedAtMs(),
                e.getUpdatedAtMs());
    }
}

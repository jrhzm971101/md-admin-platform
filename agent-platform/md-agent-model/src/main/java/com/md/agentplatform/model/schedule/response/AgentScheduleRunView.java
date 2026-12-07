package com.md.agentplatform.model.schedule.response;

import com.md.agentplatform.model.schedule.entity.AgentScheduleRunEntity;

/** 定时任务运行记录视图。 */
public record AgentScheduleRunView(
        String scheduleRunId,
        String scheduleKey,
        String agentName,
        String traceRunId,
        String triggerType,
        Long scheduledFireAtMs,
        Long startedAtMs,
        Long endedAtMs,
        Long durationMs,
        String status,
        String userId,
        String sessionId,
        String errorCode,
        String errorMessage,
        String outputPreview,
        Long createdAtMs) {

    public static AgentScheduleRunView of(AgentScheduleRunEntity e) {
        return new AgentScheduleRunView(
                e.getScheduleRunId(),
                e.getScheduleKey(),
                e.getAgentName(),
                e.getTraceRunId(),
                e.getTriggerType(),
                e.getScheduledFireAtMs(),
                e.getStartedAtMs(),
                e.getEndedAtMs(),
                e.getDurationMs(),
                e.getStatus(),
                e.getUserId(),
                e.getSessionId(),
                e.getErrorCode(),
                e.getErrorMessage(),
                e.getOutputPreview(),
                e.getCreatedAtMs());
    }
}

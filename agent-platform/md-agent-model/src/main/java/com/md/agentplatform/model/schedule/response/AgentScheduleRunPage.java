package com.md.agentplatform.model.schedule.response;

import java.util.List;

/** 定时任务运行记录分页。 */
public record AgentScheduleRunPage(
        long total,
        List<AgentScheduleRunView> items) {
}

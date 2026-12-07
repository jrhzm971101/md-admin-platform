package com.md.agentplatform.server.schedule;

import org.quartz.JobExecutionContext;
import org.quartz.JobExecutionException;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.scheduling.quartz.QuartzJobBean;

/**
 * Quartz 到平台 AgentManager 的唯一桥接点。
 *
 * <p>是否允许并发由 md_agent_schedule.concurrency_policy 与运行表的
 * active_lock_key 共同决定，不在 Job 类上写死。
 */
public class PlatformAgentQuartzJob extends QuartzJobBean {

    @Autowired
    private ScheduleExecutionService executionService;

    @Override
    protected void executeInternal(JobExecutionContext context) throws JobExecutionException {
        String scheduleKey = context.getMergedJobDataMap().getString("scheduleKey");
        try {
            executionService.executeScheduled(scheduleKey, context.getScheduledFireTime().getTime());
        } catch (Exception e) {
            throw new JobExecutionException(
                    "定时任务执行失败 schedule=" + scheduleKey + ": " + e.getMessage(), e, false);
        }
    }
}

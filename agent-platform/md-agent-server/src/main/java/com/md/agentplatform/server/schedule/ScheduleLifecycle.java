package com.md.agentplatform.server.schedule;

import com.md.agentplatform.server.config.AgentPlatformProperties;
import jakarta.annotation.PreDestroy;
import org.quartz.CronScheduleBuilder;
import org.quartz.JobBuilder;
import org.quartz.JobDetail;
import org.quartz.JobKey;
import org.quartz.Scheduler;
import org.quartz.SchedulerException;
import org.quartz.Trigger;
import org.quartz.TriggerBuilder;
import org.quartz.TriggerKey;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.event.EventListener;
import org.springframework.stereotype.Component;

import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;

/** 应用启动后重水化 Quartz Trigger，并定期回收失联的运行记录。 */
@Component
public class ScheduleLifecycle {

    private static final Logger log = LoggerFactory.getLogger(ScheduleLifecycle.class);
    private static final JobKey DAILY_REPORT_JOB_KEY =
            new JobKey("dailyReportSendWxJob", "internal");
    private static final TriggerKey DAILY_REPORT_TRIGGER_KEY =
            new TriggerKey("dailyReportSendWxTrigger", "internal");

    private final ScheduleAdminService schedules;
    private final ScheduleExecutionService executions;
    private final QuartzScheduleBackend quartz;
    private final Scheduler scheduler;
    private final AgentPlatformProperties properties;
    private final ScheduledExecutorService maintenance = Executors.newSingleThreadScheduledExecutor(r -> {
        Thread thread = new Thread(r, "agent-schedule-maintenance");
        thread.setDaemon(true);
        return thread;
    });

    public ScheduleLifecycle(
            ScheduleAdminService schedules,
            ScheduleExecutionService executions,
            QuartzScheduleBackend quartz,
            Scheduler scheduler,
            AgentPlatformProperties properties) {
        this.schedules = schedules;
        this.executions = executions;
        this.quartz = quartz;
        this.scheduler = scheduler;
        this.properties = properties;
    }

    @EventListener(ApplicationReadyEvent.class)
    public void start() {
        try {
            int stale = executions.expireStaleRuns();
            schedules.reconcileAll();
            registerDailyReport();
            quartz.startIfNeeded();
            maintenance.scheduleWithFixedDelay(() -> {
                try {
                    executions.expireStaleRuns();
                } catch (Exception e) {
                    log.warn("[Schedule] 回收遗留运行失败: {}", e.getMessage());
                }
            }, 5, 5, TimeUnit.MINUTES);
            log.info("[Schedule] Quartz 已启动，遗留运行回收 {} 条", stale);
        } catch (Exception e) {
            log.error("[Schedule] Quartz 启动失败", e);
            throw new IllegalStateException("定时任务调度器启动失败", e);
        }
    }

    private void registerDailyReport() throws SchedulerException {
        if (!properties.isDailyReportEnabled()) {
            if (scheduler.checkExists(DAILY_REPORT_JOB_KEY)) {
                scheduler.deleteJob(DAILY_REPORT_JOB_KEY);
                log.info("[Schedule] 内置日报任务已停用，删除遗留 Quartz Job");
            }
            return;
        }

        JobDetail job = JobBuilder.newJob(DailyReportSendWxJob.class)
                .withIdentity(DAILY_REPORT_JOB_KEY)
                .storeDurably(true)
                .build();
        scheduler.addJob(job, true);

        Trigger trigger = TriggerBuilder.newTrigger()
                .withIdentity(DAILY_REPORT_TRIGGER_KEY)
                .forJob(job)
                .withSchedule(CronScheduleBuilder
                        .cronSchedule(properties.getDailyReportCron())
                        .inTimeZone(java.util.TimeZone.getTimeZone("Asia/Shanghai"))
                        .withMisfireHandlingInstructionDoNothing())
                .build();
        if (scheduler.checkExists(DAILY_REPORT_TRIGGER_KEY)) {
            scheduler.rescheduleJob(DAILY_REPORT_TRIGGER_KEY, trigger);
        } else {
            scheduler.scheduleJob(trigger);
        }
        log.info("[Schedule] 内置日报任务已注册 cron={}", properties.getDailyReportCron());
    }

    @PreDestroy
    public void stop() {
        maintenance.shutdownNow();
    }
}

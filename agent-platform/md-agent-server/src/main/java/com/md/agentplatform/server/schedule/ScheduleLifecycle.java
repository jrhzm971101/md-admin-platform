package com.md.agentplatform.server.schedule;

import jakarta.annotation.PreDestroy;
import org.quartz.SchedulerException;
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

    private final ScheduleAdminService schedules;
    private final ScheduleExecutionService executions;
    private final QuartzScheduleBackend quartz;
    private final ScheduledExecutorService maintenance = Executors.newSingleThreadScheduledExecutor(r -> {
        Thread thread = new Thread(r, "agent-schedule-maintenance");
        thread.setDaemon(true);
        return thread;
    });

    public ScheduleLifecycle(
            ScheduleAdminService schedules,
            ScheduleExecutionService executions,
            QuartzScheduleBackend quartz) {
        this.schedules = schedules;
        this.executions = executions;
        this.quartz = quartz;
    }

    @EventListener(ApplicationReadyEvent.class)
    public void start() {
        try {
            int stale = executions.expireStaleRuns();
            schedules.reconcileAll();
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

    @PreDestroy
    public void stop() {
        maintenance.shutdownNow();
    }
}

package com.md.agentplatform.server.schedule;

import com.md.agentplatform.model.schedule.entity.AgentScheduleEntity;
import io.agentscope.extensions.scheduler.config.ScheduleConfig;
import io.agentscope.extensions.scheduler.config.ScheduleMode;
import org.quartz.CronScheduleBuilder;
import org.quartz.CronTrigger;
import org.quartz.JobBuilder;
import org.quartz.JobDetail;
import org.quartz.JobKey;
import org.quartz.Scheduler;
import org.quartz.SchedulerException;
import org.quartz.SimpleScheduleBuilder;
import org.quartz.Trigger;
import org.quartz.TriggerBuilder;
import org.quartz.TriggerKey;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

import java.time.Instant;
import java.util.ArrayList;
import java.util.Date;
import java.util.List;
import java.util.TimeZone;

/**
 * Quartz 调度适配层。
 *
 * <p>使用 AgentScope scheduler-common 的 {@link ScheduleConfig}/{@link ScheduleMode}
 * 作为调度语义，但不使用官方的 AgentQuartzJob：本平台的任务必须调用
 * AgentManager，才能保留 Harness、权限、工具、沙箱和 Trace。
 */
@Component
public class QuartzScheduleBackend {

    private static final Logger log = LoggerFactory.getLogger(QuartzScheduleBackend.class);

    private final Scheduler scheduler;

    public QuartzScheduleBackend(Scheduler scheduler) {
        this.scheduler = scheduler;
    }

    public ScheduleConfig toAgentScopeSchedule(AgentScheduleEntity schedule) {
        ScheduleConfig.Builder builder = ScheduleConfig.builder()
                .zoneId(ScheduleConstants.zoneOf(schedule.getZoneId()).getId());
        if (schedule.getInitialDelayMs() != null && schedule.getInitialDelayMs() > 0) {
            builder.initialDelay(schedule.getInitialDelayMs());
        }
        return switch (schedule.getScheduleMode()) {
            case "CRON" -> builder.cron(schedule.getCronExpression()).build();
            case "FIXED_RATE" -> builder.fixedRate(schedule.getFixedRateMs()).build();
            case "FIXED_DELAY" -> builder.fixedDelay(schedule.getFixedDelayMs()).build();
            default -> throw new IllegalArgumentException(
                    "不支持的调度模式: " + schedule.getScheduleMode());
        };
    }

    public void upsert(AgentScheduleEntity schedule) throws SchedulerException {
        ScheduleConfig config = toAgentScopeSchedule(schedule);
        JobKey jobKey = jobKey(schedule.getScheduleKey());
        TriggerKey triggerKey = triggerKey(schedule.getScheduleKey());

        JobDetail job = JobBuilder.newJob(PlatformAgentQuartzJob.class)
                .withIdentity(jobKey)
                .usingJobData("scheduleKey", schedule.getScheduleKey())
                .storeDurably(true)
                .build();
        scheduler.addJob(job, true);

        Date startAt = config.getInitialDelay() == null
                ? new Date()
                : new Date(System.currentTimeMillis() + config.getInitialDelay());
        TimeZone zone = TimeZone.getTimeZone(config.getZoneId());
        Trigger trigger;
        switch (config.getScheduleMode()) {
            case CRON -> {
                CronScheduleBuilder cron = CronScheduleBuilder
                        .cronSchedule(config.getCronExpression())
                        .inTimeZone(zone);
                cron = switch (schedule.getMisfirePolicy()) {
                    case "FIRE_ONCE" -> cron.withMisfireHandlingInstructionFireAndProceed();
                    default -> cron.withMisfireHandlingInstructionDoNothing();
                };
                trigger = TriggerBuilder.newTrigger()
                        .withIdentity(triggerKey)
                        .forJob(job)
                        .startAt(startAt)
                        .withSchedule(cron)
                        .build();
            }
            case FIXED_RATE -> trigger = TriggerBuilder.newTrigger()
                    .withIdentity(triggerKey)
                    .forJob(job)
                    .startAt(startAt)
                    .withSchedule(SimpleScheduleBuilder.simpleSchedule()
                            .withIntervalInMilliseconds(config.getFixedRate())
                            .repeatForever())
                    .build();
            case FIXED_DELAY -> trigger = TriggerBuilder.newTrigger()
                    .withIdentity(triggerKey)
                    .forJob(job)
                    .startAt(startAt)
                    .build();
            default -> throw new IllegalArgumentException(
                    "不支持的调度模式: " + config.getScheduleMode());
        }
        if (scheduler.checkExists(triggerKey)) {
            scheduler.rescheduleJob(triggerKey, trigger);
        } else {
            scheduler.scheduleJob(trigger);
        }
        log.info("[Schedule] Quartz 已同步 key={} mode={}",
                schedule.getScheduleKey(), schedule.getScheduleMode());
    }

    public void pause(String scheduleKey) throws SchedulerException {
        scheduler.pauseJob(jobKey(scheduleKey));
    }

    public void resume(String scheduleKey) throws SchedulerException {
        scheduler.resumeJob(jobKey(scheduleKey));
    }

    public void delete(String scheduleKey) throws SchedulerException {
        scheduler.deleteJob(jobKey(scheduleKey));
    }

    public void rescheduleFixedDelay(String scheduleKey, long delayMs) throws SchedulerException {
        JobKey jobKey = jobKey(scheduleKey);
        TriggerKey triggerKey = triggerKey(scheduleKey);
        Trigger trigger = TriggerBuilder.newTrigger()
                .withIdentity(triggerKey)
                .forJob(jobKey)
                .startAt(new Date(System.currentTimeMillis() + Math.max(1L, delayMs)))
                .build();
        if (scheduler.rescheduleJob(triggerKey, trigger) == null) {
            scheduler.scheduleJob(trigger);
        }
    }

    public Long nextFireAtMs(String scheduleKey) throws SchedulerException {
        JobKey jobKey = jobKey(scheduleKey);
        List<? extends Trigger> triggers = scheduler.getTriggersOfJob(jobKey);
        if (triggers == null || triggers.isEmpty()) {
            return null;
        }
        Date next = triggers.get(0).getNextFireTime();
        return next == null ? null : next.getTime();
    }

    public List<Long> nextFireTimesMs(AgentScheduleEntity schedule, int count) {
        try {
            ScheduleConfig config = toAgentScopeSchedule(schedule);
            List<Long> result = new ArrayList<>();
            Date next = config.getInitialDelay() == null
                    ? new Date()
                    : new Date(System.currentTimeMillis() + config.getInitialDelay());
            if (config.getScheduleMode() == ScheduleMode.CRON) {
                org.quartz.CronExpression expression =
                        new org.quartz.CronExpression(config.getCronExpression());
                expression.setTimeZone(TimeZone.getTimeZone(config.getZoneId()));
                Date cursor = next;
                for (int i = 0; i < count; i++) {
                    cursor = expression.getNextValidTimeAfter(cursor);
                    if (cursor == null) {
                        break;
                    }
                    result.add(cursor.getTime());
                }
            } else {
                long interval = config.getScheduleMode() == ScheduleMode.FIXED_RATE
                        ? config.getFixedRate() : config.getFixedDelay();
                for (int i = 0; i < count; i++) {
                    result.add(next.getTime() + i * interval);
                }
            }
            return result;
        } catch (Exception e) {
            return List.of();
        }
    }

    public void startIfNeeded() throws SchedulerException {
        if (!scheduler.isStarted()) {
            scheduler.start();
        }
    }

    public boolean isStarted() throws SchedulerException {
        return scheduler.isStarted();
    }

    private static JobKey jobKey(String scheduleKey) {
        return new JobKey(ScheduleConstants.JOB_PREFIX + scheduleKey, ScheduleConstants.JOB_GROUP);
    }

    private static TriggerKey triggerKey(String scheduleKey) {
        return new TriggerKey(ScheduleConstants.JOB_PREFIX + scheduleKey, ScheduleConstants.JOB_GROUP);
    }
}

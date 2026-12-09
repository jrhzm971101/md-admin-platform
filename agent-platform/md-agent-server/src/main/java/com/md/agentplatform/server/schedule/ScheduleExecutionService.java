package com.md.agentplatform.server.schedule;

import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import com.md.agentplatform.model.schedule.entity.AgentScheduleEntity;
import com.md.agentplatform.model.schedule.entity.AgentScheduleRunEntity;
import com.md.agentplatform.model.schedule.response.AgentScheduleRunPage;
import com.md.agentplatform.model.schedule.response.AgentScheduleRunView;
import com.md.agentplatform.model.trace.model.AgentTraceRun;
import com.md.agentplatform.server.agent.AgentManager;
import com.md.agentplatform.server.config.PlatformRuntimeProperties;
import com.md.agentplatform.server.controlplane.store.ControlPlaneStore;
import com.md.agentplatform.server.runtime.AgentRunExecutionStore;
import com.md.agentplatform.server.runtime.RunAlreadyActiveException;
import com.md.agentplatform.server.schedule.store.ScheduleMapper;
import com.md.agentplatform.server.schedule.store.ScheduleRunMapper;
import com.md.agentplatform.server.trace.AgentTraceRegistry;
import com.md.agentplatform.server.trace.TraceRunIdGenerator;
import io.agentscope.core.agent.RuntimeContext;
import io.agentscope.core.event.AgentResultEvent;
import io.agentscope.core.event.RequireUserConfirmEvent;
import io.agentscope.core.message.Msg;
import io.agentscope.core.message.MsgRole;
import org.quartz.SchedulerException;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.scheduling.annotation.Async;
import org.springframework.stereotype.Service;

import java.time.Duration;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.ZonedDateTime;
import java.time.format.DateTimeFormatter;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;

/**
 * 定时任务执行器。
 *
 * <p>Quartz 只负责触发，实际执行统一经过 AgentManager，因而保留 Harness、
 * 权限、工具、沙箱、状态存储和 Trace 语义。
 */
@Service
public class ScheduleExecutionService {

    private static final Logger log = LoggerFactory.getLogger(ScheduleExecutionService.class);
    private final ScheduleMapper scheduleMapper;
    private final ScheduleRunMapper runMapper;
    private final ObjectProvider<AgentManager> agentManagerProvider;
    private final ControlPlaneStore controlPlaneStore;
    private final AgentRunExecutionStore executionStore;
    private final QuartzScheduleBackend quartz;
    private final PlatformRuntimeProperties runtimeProperties;

    public ScheduleExecutionService(
            ScheduleMapper scheduleMapper,
            ScheduleRunMapper runMapper,
            ObjectProvider<AgentManager> agentManagerProvider,
            ControlPlaneStore controlPlaneStore,
            AgentRunExecutionStore executionStore,
            QuartzScheduleBackend quartz,
            PlatformRuntimeProperties runtimeProperties) {
        this.scheduleMapper = scheduleMapper;
        this.runMapper = runMapper;
        this.agentManagerProvider = agentManagerProvider;
        this.controlPlaneStore = controlPlaneStore;
        this.executionStore = executionStore;
        this.quartz = quartz;
        this.runtimeProperties = runtimeProperties;
    }

    public void executeScheduled(String scheduleKey, long fireAtMs) {
        AgentScheduleEntity schedule = scheduleMapper.selectById(scheduleKey);
        if (schedule == null || !"ENABLED".equals(schedule.getState())) {
            log.warn("[Schedule] 跳过无效或已停用任务 key={}", scheduleKey);
            return;
        }
        AgentScheduleRunEntity run = createRun(schedule, "SCHEDULED", fireAtMs,
                "schedule:" + scheduleKey);
        executeRun(run.getScheduleRunId());
    }

    public AgentScheduleRunEntity createRun(
            AgentScheduleEntity schedule,
            String triggerType,
            long fireAtMs,
            String actor) {
        long now = System.currentTimeMillis();
        String runId = "sr-" + UUID.randomUUID().toString().replace("-", "");
        AgentScheduleRunEntity run = baseRun(schedule, runId, triggerType, fireAtMs, actor, now);
        run.setStatus("RUNNING");
        run.setStartedAtMs(now);
        run.setTraceRunId(TraceRunIdGenerator.next());
        if ("SKIP".equals(schedule.getConcurrencyPolicy())) {
            run.setActiveLockKey(schedule.getScheduleKey());
        }
        try {
            runMapper.insert(run);
            return run;
        } catch (DuplicateKeyException conflict) {
            AgentScheduleRunEntity skipped = baseRun(
                    schedule,
                    "sr-" + UUID.randomUUID().toString().replace("-", ""),
                    triggerType,
                    fireAtMs,
                    actor,
                    now);
            skipped.setStatus("SKIPPED");
            skipped.setStartedAtMs(now);
            skipped.setEndedAtMs(now);
            skipped.setDurationMs(0L);
            skipped.setErrorCode("OVERLAP");
            skipped.setErrorMessage("上一次执行尚未结束，按 SKIP 策略跳过本次触发");
            runMapper.insert(skipped);
            log.warn("[Schedule] 并发跳过 key={} trigger={}", schedule.getScheduleKey(), triggerType);
            return skipped;
        }
    }

    @Async("agentExecutor")
    public void executeAsync(String scheduleRunId) {
        executeRun(scheduleRunId);
    }

    public void executeRun(String scheduleRunId) {
        AgentScheduleRunEntity run = runMapper.selectById(scheduleRunId);
        if (run == null || !"RUNNING".equals(run.getStatus())) {
            return;
        }
        AgentScheduleEntity schedule = scheduleMapper.selectById(run.getScheduleKey());
        if (schedule == null) {
            finish(run, "FAILED", "SCHEDULE_NOT_FOUND", "定时任务定义不存在", null);
            return;
        }
        if (!"ENABLED".equals(schedule.getState()) && "SCHEDULED".equals(run.getTriggerType())) {
            finish(run, "SKIPPED", "SCHEDULE_DISABLED", "任务已停用或删除", null);
            return;
        }

        long started = System.currentTimeMillis();
        AtomicReference<Msg> result = new AtomicReference<>();
        AtomicBoolean approvalRequired = new AtomicBoolean();

        try {
            RuntimeContext ctx = runtimeContext(schedule, run);
            List<Msg> input = List.of(
                    Msg.builder()
                            .role(MsgRole.USER)
                            .textContent("定时任务触发时间: "
                                    + formatTime(run.getScheduledFireAtMs(), schedule.getZoneId()))
                            .build(),
                    Msg.builder().role(MsgRole.USER).textContent(resolveInput(schedule)).build());
            agentManagerProvider.getObject().stream(schedule.getAgentName(), input, ctx)
                    .doOnNext(event -> {
                        if (event instanceof AgentResultEvent done && done.getResult() != null) {
                            result.set(done.getResult());
                        }
                        if (event instanceof RequireUserConfirmEvent) {
                            approvalRequired.set(true);
                        }
                    })
                    .takeUntil(event -> event instanceof RequireUserConfirmEvent)
                    .timeout(Duration.ofMillis(schedule.getRunTimeoutMs()))
                    .blockLast();

            if (approvalRequired.get()) {
                finish(run, "FAILED", "APPROVAL_REQUIRED",
                        "定时任务遇到需要人工确认的工具调用，已终止本次执行", null);
            } else {
                Msg answer = result.get();
                finish(run, "SUCCEEDED", null, null,
                        answer == null ? null : preview(answer.getTextContent()));
            }
        } catch (RunAlreadyActiveException conflict) {
            finish(run, "SKIPPED", "AGENT_SESSION_BUSY",
                    "同 Agent/用户/会话已有执行正在运行", null);
        } catch (Exception e) {
            boolean timeout = e.getClass().getSimpleName().contains("Timeout");
            finish(run, timeout ? "TIMEOUT" : "FAILED",
                    timeout ? "RUN_TIMEOUT" : "RUN_FAILED",
                    e.getMessage() == null ? e.getClass().getSimpleName() : e.getMessage(),
                    null);
            log.error("[Schedule] 执行失败 key={} run={} elapsed={}ms",
                    schedule.getScheduleKey(), scheduleRunId,
                    System.currentTimeMillis() - started, e);
        } finally {
            AgentScheduleEntity latest = scheduleMapper.selectById(schedule.getScheduleKey());
            if (latest != null
                    && "ENABLED".equals(latest.getState())
                    && "FIXED_DELAY".equals(latest.getScheduleMode())) {
                try {
                    quartz.rescheduleFixedDelay(
                            latest.getScheduleKey(), latest.getFixedDelayMs());
                } catch (SchedulerException e) {
                    log.error("[Schedule] 固定延迟任务续排失败 key={}",
                            latest.getScheduleKey(), e);
                }
            }
            updateScheduleAfterRun(schedule, runMapper.selectById(scheduleRunId));
        }
    }

    public AgentScheduleRunPage listRuns(
            String scheduleKey,
            String status,
            int limit,
            int offset) {
        int safeLimit = Math.max(1, Math.min(limit, 200));
        int safeOffset = Math.max(0, offset);
        var query = Wrappers.<AgentScheduleRunEntity>lambdaQuery()
                .eq(AgentScheduleRunEntity::getScheduleKey, scheduleKey)
                .eq(status != null && !status.isBlank(), AgentScheduleRunEntity::getStatus, status);
        long total = runMapper.selectCount(query);
        List<AgentScheduleRunEntity> records = runMapper.selectList(
                query.orderByDesc(AgentScheduleRunEntity::getCreatedAtMs)
                        .last("LIMIT " + safeLimit + " OFFSET " + safeOffset));
        return new AgentScheduleRunPage(
                total,
                records.stream().map(AgentScheduleRunView::of).toList());
    }

    public AgentScheduleRunView getRun(String scheduleRunId) {
        AgentScheduleRunEntity run = runMapper.selectById(scheduleRunId);
        return run == null ? null : AgentScheduleRunView.of(run);
    }

    public boolean cancelRun(String scheduleRunId, String actor) {
        AgentScheduleRunEntity run = runMapper.selectById(scheduleRunId);
        if (run == null || run.getTraceRunId() == null) {
            return false;
        }
        return executionStore.requestCancel(run.getTraceRunId(), actor, "用户取消定时任务", System.currentTimeMillis());
    }

    public int expireStaleRuns() {
        List<AgentScheduleRunEntity> running = runMapper.selectList(
                Wrappers.<AgentScheduleRunEntity>lambdaQuery()
                        .eq(AgentScheduleRunEntity::getStatus, "RUNNING"));
        int changed = 0;
        long now = System.currentTimeMillis();
        for (AgentScheduleRunEntity run : running) {
            AgentScheduleEntity schedule = scheduleMapper.selectById(run.getScheduleKey());
            long timeout = schedule == null || schedule.getRunTimeoutMs() == null
                    ? runtimeProperties.getSchedule().getDefaultTimeoutMs()
                    : schedule.getRunTimeoutMs();
            if (run.getStartedAtMs() != null
                    && run.getStartedAtMs() + timeout + 60_000L < now) {
                finish(run, "ORPHANED", "RUN_ORPHANED", "执行进程失联或超过租约时间", null);
                changed++;
            }
        }
        return changed;
    }

    private RuntimeContext runtimeContext(AgentScheduleEntity schedule, AgentScheduleRunEntity run) {
        String sessionId = switch (schedule.getSessionPolicy()) {
            case "PER_RUN" -> "schedule-" + schedule.getScheduleKey() + "-" + run.getScheduleRunId();
            case "STABLE" -> "schedule-" + schedule.getScheduleKey();
            default -> "schedule-" + schedule.getScheduleKey() + "-"
                    + LocalDate.now(ScheduleConstants.zoneOf(schedule.getZoneId()))
                    .format(DateTimeFormatter.BASIC_ISO_DATE);
        };
        run.setSessionId(sessionId);
        run.setUserId("schedule:" + schedule.getScheduleKey());
        runMapper.updateById(run);
        return RuntimeContext.builder()
                .userId(run.getUserId())
                .sessionId(sessionId)
                .put(AgentTraceRegistry.RUN_ID_ATTR, run.getTraceRunId())
                .put(AgentTraceRegistry.SOURCE_ATTR, AgentTraceRun.SOURCE_SCHEDULE)
                .put(ScheduleToolContext.class, new ScheduleToolContext(
                        schedule.getAgentName(), run.getUserId()))
                .build();
    }

    private String resolveInput(AgentScheduleEntity schedule) {
        if (schedule.getPromptKey() != null && !schedule.getPromptKey().isBlank()) {
            var prompt = controlPlaneStore.findPrompt(schedule.getPromptKey());
            if (prompt == null || prompt.getBody() == null || prompt.getBody().isBlank()) {
                throw new IllegalStateException("Prompt 不存在或正文为空: " + schedule.getPromptKey());
            }
            return prompt.getBody();
        }
        return schedule.getTaskText();
    }

    private void finish(
            AgentScheduleRunEntity run,
            String status,
            String errorCode,
            String errorMessage,
            String outputPreview) {
        long now = System.currentTimeMillis();
        run.setStatus(status);
        run.setEndedAtMs(now);
        run.setDurationMs(run.getStartedAtMs() == null ? 0L : now - run.getStartedAtMs());
        run.setErrorCode(errorCode);
        run.setErrorMessage(errorMessage);
        run.setOutputPreview(outputPreview);
        run.setActiveLockKey(null);
        runMapper.updateById(run);
    }

    private void updateScheduleAfterRun(AgentScheduleEntity schedule, AgentScheduleRunEntity run) {
        AgentScheduleEntity latest = scheduleMapper.selectById(schedule.getScheduleKey());
        if (latest == null) {
            return;
        }
        latest.setLastRunAtMs(System.currentTimeMillis());
        latest.setLastRunStatus(run == null ? "UNKNOWN" : run.getStatus());
        latest.setLastScheduleRunId(run == null ? null : run.getScheduleRunId());
        try {
            latest.setNextFireAtMs(quartz.nextFireAtMs(schedule.getScheduleKey()));
        } catch (SchedulerException e) {
            latest.setNextFireAtMs(null);
        }
        latest.setUpdatedAtMs(System.currentTimeMillis());
        scheduleMapper.updateById(latest);
    }

    private static AgentScheduleRunEntity baseRun(
            AgentScheduleEntity schedule,
            String runId,
            String triggerType,
            long fireAtMs,
            String actor,
            long now) {
        AgentScheduleRunEntity run = new AgentScheduleRunEntity();
        run.setScheduleRunId(runId);
        run.setScheduleKey(schedule.getScheduleKey());
        run.setAgentName(schedule.getAgentName());
        run.setTriggerType(triggerType);
        run.setScheduledFireAtMs(fireAtMs);
        run.setCreatedAtMs(now);
        run.setUserId("schedule:" + schedule.getScheduleKey());
        return run;
    }

    private String preview(String text) {
        if (text == null) {
            return null;
        }
        int limit = runtimeProperties.getSchedule().getOutputPreviewChars();
        return text.length() <= limit ? text : text.substring(0, limit) + "…";
    }

    private static String formatTime(long epochMs, String zoneId) {
        return ZonedDateTime.ofInstant(java.time.Instant.ofEpochMilli(epochMs),
                        ScheduleConstants.zoneOf(zoneId))
                .format(DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss XXX"));
    }
}

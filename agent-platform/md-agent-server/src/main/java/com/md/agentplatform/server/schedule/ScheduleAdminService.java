package com.md.agentplatform.server.schedule;

import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import com.md.agentplatform.model.schedule.entity.AgentScheduleEntity;
import com.md.agentplatform.model.schedule.entity.AgentScheduleRunEntity;
import com.md.agentplatform.model.schedule.request.AgentScheduleUpsertRequest;
import com.md.agentplatform.model.schedule.response.AgentScheduleRunView;
import com.md.agentplatform.model.schedule.response.AgentScheduleValidationView;
import com.md.agentplatform.model.schedule.response.AgentScheduleView;
import com.md.agentplatform.model.common.response.PageResult;
import com.md.agentplatform.server.agent.AgentDefinitionResolver;
import com.md.agentplatform.server.config.PlatformRuntimeProperties;
import com.md.agentplatform.server.common.PageQuery;
import com.md.agentplatform.server.controlplane.store.ControlPlaneStore;
import com.md.agentplatform.server.schedule.store.ScheduleMapper;
import com.md.agentplatform.server.schedule.store.ScheduleRunMapper;
import org.quartz.CronExpression;
import org.quartz.SchedulerException;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

import java.time.ZoneId;
import java.time.ZonedDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.UUID;

/**
 * 定时任务定义服务。
 *
 * <p>页面 Controller 与 Agent 的 schedule 工具都调用本类，保证两个入口使用
 * 完全相同的校验、归属、同步和审计规则。
 */
@Service
public class ScheduleAdminService {

    private static final Logger log = LoggerFactory.getLogger(ScheduleAdminService.class);

    private final ScheduleMapper scheduleMapper;
    private final ScheduleRunMapper runMapper;
    private final QuartzScheduleBackend quartz;
    private final AgentDefinitionResolver agentDefinitions;
    private final ControlPlaneStore controlPlaneStore;
    private final ScheduleExecutionService executionService;
    private final PlatformRuntimeProperties runtimeProperties;

    public ScheduleAdminService(
            ScheduleMapper scheduleMapper,
            ScheduleRunMapper runMapper,
            QuartzScheduleBackend quartz,
            AgentDefinitionResolver agentDefinitions,
            ControlPlaneStore controlPlaneStore,
            ScheduleExecutionService executionService,
            PlatformRuntimeProperties runtimeProperties) {
        this.scheduleMapper = scheduleMapper;
        this.runMapper = runMapper;
        this.quartz = quartz;
        this.agentDefinitions = agentDefinitions;
        this.controlPlaneStore = controlPlaneStore;
        this.executionService = executionService;
        this.runtimeProperties = runtimeProperties;
    }

    public List<AgentScheduleView> list(String keyword, String state, String agentName) {
        String search = keyword == null ? "" : keyword.trim().toLowerCase();
        return scheduleMapper.selectList(Wrappers.<AgentScheduleEntity>lambdaQuery()
                        .orderByDesc(AgentScheduleEntity::getUpdatedAtMs))
                .stream()
                .filter(row -> state == null || state.isBlank() || state.equalsIgnoreCase(row.getState()))
                .filter(row -> agentName == null || agentName.isBlank() || agentName.equals(row.getAgentName()))
                .filter(row -> search.isEmpty()
                        || contains(row.getScheduleKey(), search)
                        || contains(row.getDisplayName(), search)
                        || contains(row.getAgentName(), search)
                        || contains(row.getDescription(), search))
                .map(AgentScheduleView::of)
                .toList();
    }

    public PageResult<AgentScheduleView> listPage(
            String keyword,
            String state,
            String agentName,
            int page,
            int size,
            Set<String> grantedKeys,
            String username) {
        PageQuery pageQuery = PageQuery.of(page, size);
        var query = Wrappers.<AgentScheduleEntity>lambdaQuery()
                .and(keyword != null && !keyword.isBlank(), wrapper -> wrapper
                        .like(AgentScheduleEntity::getScheduleKey, keyword.trim())
                        .or().like(AgentScheduleEntity::getDisplayName, keyword.trim())
                        .or().like(AgentScheduleEntity::getAgentName, keyword.trim())
                        .or().like(AgentScheduleEntity::getDescription, keyword.trim()))
                .eq(state != null && !state.isBlank(),
                        AgentScheduleEntity::getState, state == null ? null : state.trim())
                .eq(agentName != null && !agentName.isBlank(),
                        AgentScheduleEntity::getAgentName,
                        agentName == null ? null : agentName.trim());
        if (grantedKeys != null || (username != null && !username.isBlank())) {
            query.and(wrapper -> {
                boolean hasOwner = username != null && !username.isBlank();
                if (hasOwner) {
                    wrapper.eq(AgentScheduleEntity::getCreatedBy, username);
                }
                if (grantedKeys != null && !grantedKeys.isEmpty()) {
                    if (hasOwner) {
                        wrapper.or();
                    }
                    wrapper.in(AgentScheduleEntity::getScheduleKey, grantedKeys);
                }
                if (!hasOwner && (grantedKeys == null || grantedKeys.isEmpty())) {
                    wrapper.apply("1 = 0");
                }
            });
        }
        long total = scheduleMapper.selectCount(query);
        List<AgentScheduleView> rows = scheduleMapper.selectList(query
                        .orderByDesc(AgentScheduleEntity::getUpdatedAtMs)
                        .orderByAsc(AgentScheduleEntity::getScheduleKey)
                        .last("LIMIT " + pageQuery.size() + " OFFSET " + pageQuery.offset()))
                .stream().map(AgentScheduleView::of).toList();
        return PageResult.of(rows, total, pageQuery.page(), pageQuery.size());
    }

    public AgentScheduleEntity find(String scheduleKey) {
        return scheduleKey == null || scheduleKey.isBlank()
                ? null : scheduleMapper.selectById(scheduleKey.trim());
    }

    public List<AgentScheduleView> listOwned(String actor, String agentName) {
        return scheduleMapper.selectList(Wrappers.<AgentScheduleEntity>lambdaQuery()
                        .eq(AgentScheduleEntity::getCreatedBy, actor)
                        .eq(agentName != null && !agentName.isBlank(),
                                AgentScheduleEntity::getAgentName, agentName)
                        .orderByDesc(AgentScheduleEntity::getUpdatedAtMs))
                .stream().map(AgentScheduleView::of).toList();
    }

    public AgentScheduleEntity requireOwned(String scheduleKey, String actor) {
        AgentScheduleEntity entity = require(scheduleKey);
        if (!actor.equals(entity.getCreatedBy())) {
            throw new IllegalStateException("只能管理自己创建的定时任务: " + scheduleKey);
        }
        return entity;
    }

    @Transactional
    public AgentScheduleView create(
            AgentScheduleUpsertRequest request,
            String actor,
            String forcedAgentName,
            boolean enable) {
        AgentScheduleEntity entity = new AgentScheduleEntity();
        entity.setScheduleKey(nextKey());
        apply(entity, request, forcedAgentName);
        long now = System.currentTimeMillis();
        entity.setState("DISABLED");
        entity.setCreatedBy(actor);
        entity.setUpdatedBy(actor);
        entity.setCreatedAtMs(now);
        entity.setUpdatedAtMs(now);
        ensureQuota(actor, entity.getAgentName());
        scheduleMapper.insert(entity);
        if (enable) {
            entity.setState("ENABLED");
            entity.setUpdatedBy(actor);
            entity.setUpdatedAtMs(System.currentTimeMillis());
            scheduleMapper.updateById(entity);
            afterCommit(() -> syncNow(entity.getScheduleKey(), actor));
        }
        return AgentScheduleView.of(entity);
    }

    @Transactional
    public AgentScheduleView update(
            String scheduleKey,
            AgentScheduleUpsertRequest request,
            String actor) {
        AgentScheduleEntity entity = require(scheduleKey);
        apply(entity, request, null);
        entity.setUpdatedBy(actor);
        entity.setUpdatedAtMs(System.currentTimeMillis());
        scheduleMapper.updateById(entity);
        if ("ENABLED".equals(entity.getState()) || "PAUSED".equals(entity.getState())) {
            afterCommit(() -> syncNow(scheduleKey, actor));
        }
        return AgentScheduleView.of(entity);
    }

    @Transactional
    public AgentScheduleView enable(String scheduleKey, String actor) {
        AgentScheduleEntity entity = require(scheduleKey);
        validateEntity(entity);
        entity.setState("ENABLED");
        entity.setUpdatedBy(actor);
        entity.setUpdatedAtMs(System.currentTimeMillis());
        scheduleMapper.updateById(entity);
        afterCommit(() -> syncNow(scheduleKey, actor));
        return AgentScheduleView.of(entity);
    }

    @Transactional
    public AgentScheduleView pause(String scheduleKey, String actor) {
        AgentScheduleEntity entity = require(scheduleKey);
        entity.setState("PAUSED");
        entity.setNextFireAtMs(null);
        touch(entity, actor);
        afterCommit(() -> pauseNow(scheduleKey, actor));
        return AgentScheduleView.of(entity);
    }

    @Transactional
    public AgentScheduleView resume(String scheduleKey, String actor) {
        AgentScheduleEntity entity = require(scheduleKey);
        validateEntity(entity);
        entity.setState("ENABLED");
        touch(entity, actor);
        afterCommit(() -> syncNow(scheduleKey, actor));
        return AgentScheduleView.of(entity);
    }

    @Transactional
    public AgentScheduleView disable(String scheduleKey, String actor) {
        AgentScheduleEntity entity = require(scheduleKey);
        entity.setState("DISABLED");
        entity.setNextFireAtMs(null);
        entity.setSyncError(null);
        touch(entity, actor);
        afterCommit(() -> deleteTriggerNow(scheduleKey, actor));
        return AgentScheduleView.of(entity);
    }

    @Transactional
    public void delete(String scheduleKey, String actor) {
        AgentScheduleEntity entity = require(scheduleKey);
        scheduleMapper.deleteById(scheduleKey);
        afterCommit(() -> {
            try {
                quartz.delete(scheduleKey);
            } catch (SchedulerException e) {
                log.warn("[Schedule] 删除 Quartz Job 失败 key={} err={}",
                        scheduleKey, e.getMessage());
            }
        });
        log.info("[Schedule] 已删除 key={} actor={}", scheduleKey, actor);
    }

    public AgentScheduleValidationView validate(AgentScheduleUpsertRequest request, String forcedAgentName) {
        AgentScheduleEntity entity = new AgentScheduleEntity();
        List<String> violations = new ArrayList<>();
        try {
            apply(entity, request, forcedAgentName);
            validateEntity(entity, violations);
        } catch (RuntimeException e) {
            violations.add(e.getMessage());
        }
        return new AgentScheduleValidationView(
                violations.isEmpty(),
                List.copyOf(violations),
                violations.isEmpty() ? quartz.nextFireTimesMs(entity, 5) : List.of(),
                entity.getZoneId());
    }

    public List<Long> nextFireTimes(String scheduleKey, int count) {
        AgentScheduleEntity entity = require(scheduleKey);
        return quartz.nextFireTimesMs(entity, Math.max(1, Math.min(count, 20)));
    }

    public AgentScheduleRunView runNow(String scheduleKey, String actor) {
        AgentScheduleEntity schedule = require(scheduleKey);
        AgentScheduleRunEntity run = executionService.createRun(schedule, "MANUAL",
                System.currentTimeMillis(), actor);
        executionService.executeAsync(run.getScheduleRunId());
        return AgentScheduleRunView.of(runMapper.selectById(run.getScheduleRunId()));
    }

    public AgentScheduleRunView markRunStatus(
            String scheduleKey,
            String status,
            long runAtMs,
            String scheduleRunId) {
        AgentScheduleEntity entity = require(scheduleKey);
        entity.setLastRunAtMs(runAtMs);
        entity.setLastRunStatus(status);
        entity.setLastScheduleRunId(scheduleRunId);
        try {
            entity.setNextFireAtMs(quartz.nextFireAtMs(scheduleKey));
        } catch (SchedulerException ignored) {
            entity.setNextFireAtMs(null);
        }
        entity.setUpdatedAtMs(System.currentTimeMillis());
        scheduleMapper.updateById(entity);
        return AgentScheduleRunView.of(runMapper.selectById(scheduleRunId));
    }

    public void reconcileAll() {
        for (AgentScheduleEntity entity : scheduleMapper.selectList(null)) {
            if (!"ENABLED".equals(entity.getState()) && !"PAUSED".equals(entity.getState())) {
                continue;
            }
            try {
                validateEntity(entity);
                quartz.upsert(entity);
                if ("PAUSED".equals(entity.getState())) {
                    quartz.pause(entity.getScheduleKey());
                }
                entity.setSyncError(null);
                entity.setNextFireAtMs("PAUSED".equals(entity.getState())
                        ? null : quartz.nextFireAtMs(entity.getScheduleKey()));
            } catch (Exception e) {
                entity.setState("SYNC_ERROR");
                entity.setSyncError(e.getMessage());
                entity.setNextFireAtMs(null);
            }
            entity.setUpdatedAtMs(System.currentTimeMillis());
            scheduleMapper.updateById(entity);
        }
    }

    private void syncNow(String scheduleKey, String actor) {
        AgentScheduleEntity entity = scheduleMapper.selectById(scheduleKey);
        if (entity == null || "DISABLED".equals(entity.getState())) {
            return;
        }
        try {
            validateEntity(entity);
            quartz.upsert(entity);
            if ("PAUSED".equals(entity.getState())) {
                quartz.pause(scheduleKey);
            }
            if (!"PAUSED".equals(entity.getState())) {
                entity.setState("ENABLED");
            }
            entity.setSyncError(null);
            entity.setNextFireAtMs("PAUSED".equals(entity.getState())
                    ? null : quartz.nextFireAtMs(scheduleKey));
        } catch (Exception e) {
            entity.setState("SYNC_ERROR");
            entity.setSyncError(e.getMessage());
            entity.setNextFireAtMs(null);
            log.error("[Schedule] 同步 Quartz 失败 key={} err={}", scheduleKey, e.getMessage());
        }
        entity.setUpdatedBy(actor);
        entity.setUpdatedAtMs(System.currentTimeMillis());
        scheduleMapper.updateById(entity);
    }

    private void pauseNow(String scheduleKey, String actor) {
        try {
            quartz.pause(scheduleKey);
            AgentScheduleEntity entity = require(scheduleKey);
            entity.setNextFireAtMs(null);
            entity.setSyncError(null);
            touch(entity, actor);
        } catch (Exception e) {
            markSyncError(scheduleKey, actor, e);
        }
    }

    private void deleteTriggerNow(String scheduleKey, String actor) {
        try {
            quartz.delete(scheduleKey);
            AgentScheduleEntity entity = require(scheduleKey);
            entity.setSyncError(null);
            touch(entity, actor);
        } catch (Exception e) {
            markSyncError(scheduleKey, actor, e);
        }
    }

    private void markSyncError(String scheduleKey, String actor, Exception e) {
        AgentScheduleEntity entity = require(scheduleKey);
        entity.setState("SYNC_ERROR");
        entity.setSyncError(e.getMessage());
        entity.setNextFireAtMs(null);
        entity.setUpdatedBy(actor);
        entity.setUpdatedAtMs(System.currentTimeMillis());
        scheduleMapper.updateById(entity);
        log.error("[Schedule] Quartz 同步失败 key={} err={}", scheduleKey, e.getMessage());
    }

    private static void afterCommit(Runnable action) {
        if (!TransactionSynchronizationManager.isSynchronizationActive()) {
            action.run();
            return;
        }
        TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
            @Override
            public void afterCommit() {
                action.run();
            }
        });
    }

    private void apply(AgentScheduleEntity entity, AgentScheduleUpsertRequest request, String forcedAgentName) {
        if (request == null) {
            throw new IllegalArgumentException("定时任务配置不能为空");
        }
        entity.setDisplayName(trim(request.displayName()));
        entity.setDescription(trim(request.description()));
        entity.setAgentName(forcedAgentName != null ? forcedAgentName.trim() : trim(request.agentName()));
        entity.setPromptKey(blankToNull(request.promptKey()));
        entity.setTaskText(blankToNull(request.taskText()));
        entity.setScheduleMode(upper(request.scheduleMode(), "CRON"));
        entity.setCronExpression(blankToNull(request.cronExpression()));
        entity.setFixedRateMs(request.fixedRateMs());
        entity.setFixedDelayMs(request.fixedDelayMs());
        entity.setInitialDelayMs(request.initialDelayMs() == null
                ? 0L : Math.max(0L, request.initialDelayMs()));
        entity.setZoneId(request.zoneId() == null || request.zoneId().isBlank()
                ? ScheduleConstants.DEFAULT_ZONE : request.zoneId().trim());
        entity.setMisfirePolicy(upper(request.misfirePolicy(), "DO_NOTHING"));
        entity.setConcurrencyPolicy(upper(request.concurrencyPolicy(), "SKIP"));
        entity.setSessionPolicy(upper(request.sessionPolicy(), "SAME_DAY"));
        entity.setRunTimeoutMs(request.runTimeoutMs() == null
                ? runtimeProperties.getSchedule().getDefaultTimeoutMs() : request.runTimeoutMs());
    }

    private void validateEntity(AgentScheduleEntity entity) {
        List<String> violations = new ArrayList<>();
        validateEntity(entity, violations);
        if (!violations.isEmpty()) {
            throw new IllegalArgumentException(String.join("；", violations));
        }
    }

    private void validateEntity(AgentScheduleEntity entity, List<String> violations) {
        if (isBlank(entity.getDisplayName())) {
            violations.add("展示名不能为空");
        }
        if (isBlank(entity.getAgentName()) || agentDefinitions.resolve(entity.getAgentName()) == null) {
            violations.add("Agent 不存在或未装配: " + entity.getAgentName());
        }
        if (isBlank(entity.getPromptKey()) && isBlank(entity.getTaskText())) {
            violations.add("promptKey 和 taskText 至少填写一个");
        }
        if (!isBlank(entity.getPromptKey())) {
            var prompt = controlPlaneStore.findPrompt(entity.getPromptKey());
            if (prompt == null || isBlank(prompt.getBody())) {
                violations.add("Prompt 不存在或正文为空: " + entity.getPromptKey());
            }
        }
        if (!ScheduleConstants.MODES.contains(entity.getScheduleMode())) {
            violations.add("scheduleMode 必须是 CRON / FIXED_RATE / FIXED_DELAY");
        }
        if ("CRON".equals(entity.getScheduleMode())) {
            if (isBlank(entity.getCronExpression())
                    || !CronExpression.isValidExpression(entity.getCronExpression())) {
                violations.add("Cron 表达式不合法");
            }
        } else if ("FIXED_RATE".equals(entity.getScheduleMode())) {
            if (entity.getFixedRateMs() == null
                    || entity.getFixedRateMs() < runtimeProperties.getSchedule().getMinIntervalMs()) {
                violations.add("固定频率不能小于 "
                        + runtimeProperties.getSchedule().getMinIntervalMs() + " 毫秒");
            }
        } else if ("FIXED_DELAY".equals(entity.getScheduleMode())) {
            if (entity.getFixedDelayMs() == null
                    || entity.getFixedDelayMs() < runtimeProperties.getSchedule().getMinIntervalMs()) {
                violations.add("固定延迟不能小于 "
                        + runtimeProperties.getSchedule().getMinIntervalMs() + " 毫秒");
            }
        }
        try {
            ZoneId.of(entity.getZoneId());
        } catch (Exception e) {
            violations.add("时区不合法: " + entity.getZoneId());
        }
        if (!ScheduleConstants.MISFIRE_POLICIES.contains(entity.getMisfirePolicy())) {
            violations.add("misfirePolicy 必须是 DO_NOTHING / FIRE_ONCE");
        }
        if (!ScheduleConstants.CONCURRENCY.contains(entity.getConcurrencyPolicy())) {
            violations.add("concurrencyPolicy 必须是 SKIP / PARALLEL");
        }
        if (!ScheduleConstants.SESSION_POLICIES.contains(entity.getSessionPolicy())) {
            violations.add("sessionPolicy 必须是 PER_RUN / SAME_DAY / STABLE");
        }
        if (entity.getRunTimeoutMs() == null
                || entity.getRunTimeoutMs() < 10_000L
                || entity.getRunTimeoutMs() > 6 * 60 * 60 * 1000L) {
            violations.add("runTimeoutMs 必须在 10 秒到 6 小时之间");
        }
    }

    private void ensureQuota(String actor, String agentName) {
        long count = scheduleMapper.selectCount(Wrappers.<AgentScheduleEntity>lambdaQuery()
                .eq(AgentScheduleEntity::getCreatedBy, actor));
        if (count >= runtimeProperties.getSchedule().getMaxPerActor()) {
            throw new IllegalStateException("个人定时任务数量已达到上限 "
                    + runtimeProperties.getSchedule().getMaxPerActor());
        }
        long agentCount = scheduleMapper.selectCount(Wrappers.<AgentScheduleEntity>lambdaQuery()
                .eq(AgentScheduleEntity::getAgentName, agentName));
        if (agentCount >= runtimeProperties.getSchedule().getMaxPerAgent()) {
            throw new IllegalStateException("该 Agent 的定时任务数量已达到上限 "
                    + runtimeProperties.getSchedule().getMaxPerAgent());
        }
    }

    private AgentScheduleEntity require(String scheduleKey) {
        AgentScheduleEntity entity = find(scheduleKey);
        if (entity == null) {
            throw new IllegalArgumentException("定时任务不存在: " + scheduleKey);
        }
        return entity;
    }

    private void touch(AgentScheduleEntity entity, String actor) {
        entity.setUpdatedBy(actor);
        entity.setUpdatedAtMs(System.currentTimeMillis());
        scheduleMapper.updateById(entity);
    }

    private static String nextKey() {
        String date = ZonedDateTime.now(ScheduleConstants.zoneOf(null))
                .toLocalDate().toString().replace("-", "");
        return "sch-" + date + "-" + UUID.randomUUID().toString().replace("-", "").substring(0, 10);
    }

    private static boolean contains(String value, String needle) {
        return value != null && value.toLowerCase().contains(needle);
    }

    private static String trim(String value) {
        return value == null ? null : value.trim();
    }

    private static String blankToNull(String value) {
        return isBlank(value) ? null : value.trim();
    }

    private static String upper(String value, String defaultValue) {
        return isBlank(value) ? defaultValue : value.trim().toUpperCase();
    }

    private static boolean isBlank(String value) {
        return value == null || value.isBlank();
    }
}

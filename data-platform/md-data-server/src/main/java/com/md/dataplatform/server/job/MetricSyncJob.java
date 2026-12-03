package com.md.dataplatform.server.job;

import com.md.dataplatform.model.metric.Grain;
import com.md.dataplatform.model.metric.MetricSyncCursor;
import com.md.dataplatform.server.config.MetricSyncProperties;
import com.md.dataplatform.server.config.RegionRegistry;
import com.md.dataplatform.server.repository.MetricSyncCursorRepository;
import com.md.dataplatform.server.service.MetricEsReplicationService;
import com.md.dataplatform.server.service.MetricFactSyncService;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import java.time.Duration;
import java.time.Instant;
import java.time.LocalDateTime;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * 指标同步调度器。
 *
 * <p>只有一个心跳（{@code tick}），每次心跳判断"谁该跑了"。这样做的原因：
 *
 * <ul>
 *   <li>同步频率是**按粒度分层**的（REALTIME 1 分钟 / HOURLY 5 分钟 / DAILY 15 分钟），
 *       注册三套 cron 会让"频率"散落在注解里；集中在一张配置表里更好审。</li>
 *   <li>**评估周期 ≠ 数据更新频率**。一条 P0 规则可能 15 分钟评估一次，
 *       但它引用的 DAILY 指标 15 分钟内根本不变，所以同步不需要跟着评估周期走。</li>
 * </ul>
 *
 * <p>区域之间串行执行、且单个 (站点, 粒度) 失败只记录不抛出：
 * **Uganda 的接口挂了不能拖累 Ghana 的数据**，反之亦然。
 */
@Component
@ConditionalOnProperty(prefix = "data-platform.metric-sync", name = "enabled", havingValue = "true")
public class MetricSyncJob {

    private static final Logger logger = LoggerFactory.getLogger(MetricSyncJob.class);

    private final Map<String, Instant> lastAttempts = new ConcurrentHashMap<>();

    private final MetricSyncProperties properties;
    private final RegionRegistry regionRegistry;
    private final MetricFactSyncService syncService;
    private final MetricEsReplicationService replicationService;
    private final MetricSyncCursorRepository cursorRepository;

    public MetricSyncJob(MetricSyncProperties properties,
                         RegionRegistry regionRegistry,
                         MetricFactSyncService syncService,
                         MetricEsReplicationService replicationService,
                         MetricSyncCursorRepository cursorRepository) {
        this.properties = properties;
        this.regionRegistry = regionRegistry;
        this.syncService = syncService;
        this.replicationService = replicationService;
        this.cursorRepository = cursorRepository;
    }

    @Scheduled(fixedDelayString = "${data-platform.metric-sync.tick:60s}",
            initialDelayString = "${data-platform.metric-sync.initial-delay:20s}")
    public void tick() {
        Instant now = Instant.now();
        for (String projectCode : regionRegistry.enabledProjectCodes()) {
            for (Grain grain : Grain.values()) {
                if (!properties.getGrains().containsKey(grain.name()) || !isDue(projectCode, grain, now)) {
                    continue;
                }
                lastAttempts.put(attemptKey(projectCode, grain), now);
                runQuietly(projectCode, grain);
            }
        }
        checkFreshness();
    }

    private void runQuietly(String projectCode, Grain grain) {
        try {
            syncService.syncIncremental(projectCode, grain);
        } catch (RuntimeException e) {
            // 同步服务内部已把失败落到游标上，这里只兜底，保证不影响下一个区域/粒度
            logger.error("[指标同步] {} {} 未捕获异常，跳过本轮", projectCode, grain, e);
        }
        try {
            replicationService.replicate(projectCode, grain);
        } catch (RuntimeException e) {
            logger.error("[ES 复制] {} {} 未捕获异常，跳过本轮（不影响告警）", projectCode, grain, e);
        }
    }

    /** 该 (站点, 粒度) 是否到点。首次（无记录）一律到点。 */
    boolean isDue(String projectCode, Grain grain, Instant now) {
        Instant last = lastAttempts.get(attemptKey(projectCode, grain));
        if (last == null) {
            return true;
        }
        Duration interval = properties.policyFor(grain).getInterval();
        return !now.isBefore(last.plus(interval));
    }

    /**
     * 新鲜度巡检：游标太久没成功收尾就报 ERROR。
     *
     * <p>这是"同步链路本身"的告警，和业务指标的告警是两回事。
     * 没有它，链路①坏了会表现为"指标数据很旧但一直是旧值"，看起来一切正常。
     */
    void checkFreshness() {
        for (MetricSyncCursor cursor : cursorRepository.findAll()) {
            // 游标行的 grain/target 由字符串解析而来，脏数据会解析成 null。
            // 不挡住的话这里会 NPE，而它抛在 tick() 里 = **整轮调度挂掉**（所有区域、所有粒度一起停）。
            if (cursor.getGrain() == null || cursor.getTarget() == null) {
                logger.error("[同步巡检] metric_sync_cursor 存在无法识别的行（grain={}, target_code），跳过该行",
                        cursor.getGrain());
                continue;
            }
            if (!"SUCCESS".equals(cursor.getLastStatus())) {
                logger.error("[同步巡检] {} {} {} 最近一次同步未成功（status={}, 连续失败={} 次）：{}",
                        cursor.getProjectCode(), cursor.getGrain(), cursor.getTarget(),
                        cursor.getLastStatus(), cursor.getConsecutiveFailures(), cursor.getLastError());
                continue;
            }
            if (!properties.getGrains().containsKey(cursor.getGrain().name())) {
                continue;
            }
            Duration staleAfter = properties.policyFor(cursor.getGrain()).getStaleAfter();
            LocalDateTime lastFinished = cursor.getLastFinishedAt();
            if (lastFinished == null
                    || Duration.between(lastFinished, LocalDateTime.now()).compareTo(staleAfter) > 0) {
                logger.error("[同步巡检] {} {} {} 数据已过期：最近成功同步于 {}，阈值 {}。"
                                + "该区间内的告警应按'数据未就绪'跳过，不得按旧值比较阈值",
                        cursor.getProjectCode(), cursor.getGrain(), cursor.getTarget(), lastFinished, staleAfter);
            }
        }
    }

    private static String attemptKey(String projectCode, Grain grain) {
        return projectCode + "|" + grain.name();
    }
}

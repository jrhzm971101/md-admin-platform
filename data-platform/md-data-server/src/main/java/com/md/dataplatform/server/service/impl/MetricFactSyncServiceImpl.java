package com.md.dataplatform.server.service.impl;

import com.md.dataplatform.model.metric.Grain;
import com.md.dataplatform.model.metric.MetricFactRow;
import com.md.dataplatform.model.metric.MetricDef;
import com.md.dataplatform.model.metric.MetricSyncCursor;
import com.md.dataplatform.model.metric.SyncOutcome;
import com.md.dataplatform.model.metric.SyncTarget;
import com.md.dataplatform.server.client.MagicQueryResult;
import com.md.dataplatform.server.client.MetricFactRowMapper;
import com.md.dataplatform.server.client.RegionMagicClient;
import com.md.dataplatform.server.config.MetricSyncProperties;
import com.md.dataplatform.server.config.RegionRegistry;
import com.md.dataplatform.server.repository.MetricDictRepository;
import com.md.dataplatform.server.repository.MetricFactRepository;
import com.md.dataplatform.server.repository.MetricSyncCursorRepository;
import com.md.dataplatform.server.service.MetricCoverageService;
import com.md.dataplatform.server.service.MetricFactSyncService;
import com.md.dataplatform.server.util.DorisSqlBuilder;
import com.md.dataplatform.server.util.RegionTimeZones;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

/**
 * 链路①实现：区域 Doris → 本地 MySQL。
 *
 * <p>流程与每一步的失败策略：
 *
 * <pre>
 * 1. 取游标（按 站点×粒度×链路 隔离）          失败 → 抛，本轮不写
 * 2. 按 etl_time 水位拉增量                     触达 LIMIT → 按天拆分重查；单日仍超 → 判 PARTIAL
 * 3. 补 D 组（UTC）与 E 组（字典冗余）          字典缺该 metric_code → 跳过该行并计数，不猜
 * 4. 事务内 upsert                              失败 → 回滚，水位不动
 * 5. 重算到齐闸门                               失败 → 只记 ERROR，不回滚已写入的数据
 * 6. 成功才推进水位
 * </pre>
 *
 * <p>"失败不推进水位"是这里唯一不能妥协的一条：一旦失败也推进，这批没拉到的行
 * 就永远不会被再拉一次 —— 而且是安静地永不。相比之下"重拉一遍"的代价只是几秒钟。
 */
@Service
public class MetricFactSyncServiceImpl implements MetricFactSyncService {

    private static final Logger logger = LoggerFactory.getLogger(MetricFactSyncServiceImpl.class);
    private static final DateTimeFormatter BATCH_STAMP = DateTimeFormatter.ofPattern("yyyyMMddHHmmss");

    private final RegionMagicClient magicClient;
    private final RegionRegistry regionRegistry;
    private final MetricSyncProperties properties;
    private final MetricFactRepository factRepository;
    private final MetricDictRepository dictRepository;
    private final MetricSyncCursorRepository cursorRepository;
    private final MetricCoverageService coverageService;
    private final TransactionTemplate transactionTemplate;

    public MetricFactSyncServiceImpl(RegionMagicClient magicClient,
                                     RegionRegistry regionRegistry,
                                     MetricSyncProperties properties,
                                     MetricFactRepository factRepository,
                                     MetricDictRepository dictRepository,
                                     MetricSyncCursorRepository cursorRepository,
                                     MetricCoverageService coverageService,
                                     TransactionTemplate transactionTemplate) {
        this.magicClient = magicClient;
        this.regionRegistry = regionRegistry;
        this.properties = properties;
        this.factRepository = factRepository;
        this.dictRepository = dictRepository;
        this.cursorRepository = cursorRepository;
        this.coverageService = coverageService;
        this.transactionTemplate = transactionTemplate;
    }

    @Override
    public SyncOutcome syncIncremental(String projectCode, Grain grain) {
        ZoneId zone = regionRegistry.zone(projectCode);
        MetricSyncCursor cursor = cursorRepository.findOrInit(projectCode, grain, SyncTarget.DORIS_TO_MYSQL);
        cursor.markStarted(newBatchId(projectCode, grain), LocalDateTime.now());
        cursorRepository.save(cursor);

        try {
            FetchResult fetch = fetchIncremental(projectCode, grain, cursor.getCursorTime(), zone);
            if (fetch.truncatedDay() != null) {
                return fail(projectCode, grain, cursor, fetch, "PARTIAL",
                        "业务日 " + fetch.truncatedDay() + " 的单日拉取仍触达 LIMIT 上限，"
                                + "数据不完整：本次不写入、不推进水位（宁可重拉，也不要残缺快照）");
            }

            Enriched enriched = enrich(fetch.rows(), projectCode, zone);
            Integer written = transactionTemplate.execute(status -> factRepository.upsertBatch(enriched.rows()));
            int writtenRows = written == null ? 0 : written;
            safeRefreshCoverage(projectCode, grain, null);

            LocalDateTime newCursor = enriched.maxEtlTime();
            if (newCursor == null && !fetch.rows().isEmpty()) {
                logger.warn("[指标同步] {} {} 拉取到 {} 行但 etl_time 全为空，水位无法推进；"
                                + "这违反了契约 2.1（etl_time 必须是写入时刻），请与大数据团队核对",
                        projectCode, grain, fetch.rows().size());
            }
            cursor.markSuccess(newCursor, writtenRows, LocalDateTime.now());
            cursorRepository.save(cursor);

            String message = "拉取 " + fetch.rows().size() + " 行，写入 " + writtenRows + " 行"
                    + (enriched.unknownMetricCodes().isEmpty()
                    ? "" : "；字典未登记指标已跳过: " + enriched.unknownMetricCodes());
            logger.info("[指标同步] {} {} 成功：{}", projectCode, grain, message);
            return new SyncOutcome(projectCode, grain, SyncTarget.DORIS_TO_MYSQL,
                    fetch.rows().size(), writtenRows, false, "SUCCESS", message);

        } catch (RuntimeException e) {
            String message = e.getClass().getSimpleName() + ": " + e.getMessage();
            logger.error("[指标同步] {} {} 失败，水位保持不变，下轮将重试", projectCode, grain, e);
            cursor.markFailed("FAILED", message, LocalDateTime.now());
            cursorRepository.save(cursor);
            return new SyncOutcome(projectCode, grain, SyncTarget.DORIS_TO_MYSQL, 0, 0, false, "FAILED", message);
        }
    }

    @Override
    public SyncOutcome rebuildDay(String projectCode, Grain grain, LocalDate statDate) {
        ZoneId zone = regionRegistry.zone(projectCode);
        int limit = properties.getFetchLimit();
        try {
            MagicQueryResult result = magicClient.query(projectCode,
                    DorisSqlBuilder.factDayQuery(projectCode, grain, statDate, limit));
            if (result.truncated(limit)) {
                String message = "业务日 " + statDate + " 的整天快照拉取触达 LIMIT 上限，"
                        + "拒绝重建：用残缺数据覆盖整天比不重建更糟";
                logger.error("[指标重建] {} {} {}", projectCode, grain, message);
                safeRefreshCoverage(projectCode, grain, statDate);
                return new SyncOutcome(projectCode, grain, SyncTarget.DORIS_TO_MYSQL,
                        result.rows().size(), 0, true, "PARTIAL", message);
            }

            Enriched enriched = enrich(result.rows(), projectCode, zone);
            Integer written = transactionTemplate.execute(status ->
                    factRepository.replaceDay(projectCode, grain, statDate, enriched.rows()));
            int writtenRows = written == null ? 0 : written;
            safeRefreshCoverage(projectCode, grain, null);

            String message = "重建业务日 " + statDate + "：拉取 " + result.rows().size()
                    + " 行，写入 " + writtenRows + " 行（先删后插）";
            logger.info("[指标重建] {} {} {}", projectCode, grain, message);
            return new SyncOutcome(projectCode, grain, SyncTarget.DORIS_TO_MYSQL,
                    result.rows().size(), writtenRows, false, "SUCCESS", message);

        } catch (RuntimeException e) {
            String message = e.getClass().getSimpleName() + ": " + e.getMessage();
            logger.error("[指标重建] {} {} 业务日 {} 失败", projectCode, grain, statDate, e);
            return new SyncOutcome(projectCode, grain, SyncTarget.DORIS_TO_MYSQL, 0, 0, false, "FAILED", message);
        }
    }

    // ────────────────────────── 内部步骤 ──────────────────────────

    /**
     * 增量拉取。窗口级截断时自动降级为**按天拆分重查** ——
     * 首次装载或大批补数时窗口必然超大，但拆到单日就几乎不可能再超。
     * 单日仍超说明 Limit 配得过小或上游单日行数异常，此时按真截断处理（失败）。
     */
    private FetchResult fetchIncremental(String projectCode, Grain grain,
                                         LocalDateTime cursorTime, ZoneId zone) {
        int limit = properties.getFetchLimit();
        int lookbackDays = properties.getLookbackDays();

        MagicQueryResult window = magicClient.query(projectCode,
                DorisSqlBuilder.factQuery(projectCode, grain, cursorTime, lookbackDays, zone, null, limit));
        if (!window.truncated(limit)) {
            return new FetchResult(window.rows(), null);
        }

        logger.warn("[指标同步] {} {} 窗口级拉取触达 LIMIT={}（自报总数={}），改为按天拆分重查",
                projectCode, grain, limit, window.declaredTotal());

        List<Map<String, Object>> all = new ArrayList<>(window.rows().size());
        for (LocalDate day : RegionTimeZones.recentDays(zone, lookbackDays)) {
            MagicQueryResult dayResult = magicClient.query(projectCode,
                    DorisSqlBuilder.factQuery(projectCode, grain, cursorTime, lookbackDays, zone, day, limit));
            if (dayResult.truncated(limit)) {
                return new FetchResult(dayResult.rows(), day);
            }
            all.addAll(dayResult.rows());
        }
        return new FetchResult(all, null);
    }

    /**
     * 补 D 组与 E 组：UTC 换算、字典冗余展开、业务键去重。
     *
     * <p>字典里查不到的 metric_code **跳过而不是猜**：没有 value_type / agg_type 的行
     * 进了事实表，报表无法判断该 sum 还是该取最新值，ES 聚合会给出错误语义。
     * 跳过会体现在到齐闸门的 COUNT_SHORT 上，是可发现的；猜则会变成静默错数。
     *
     * <p>value_type / agg_type 是枚举列，库里出现无法识别的取值时会在映射阶段就抛异常
     * （而不是被当成 NULL 跳过）—— 这是刻意的：那种值只可能来自人工改库，
     * 属于数据完整性问题，让整轮同步失败比静默少几个指标更容易被发现。
     */
    private Enriched enrich(List<Map<String, Object>> rawRows, String projectCode, ZoneId zone) {
        Map<String, MetricDef> dict = dictRepository.loadByProject(projectCode);
        Map<String, MetricFactRow> byKey = new LinkedHashMap<>();
        Set<String> unknownCodes = new LinkedHashSet<>();
        int duplicates = 0;

        for (Map<String, Object> raw : rawRows) {
            MetricFactRow row = MetricFactRowMapper.fromDoris(raw, projectCode, zone);

            MetricDef def = dict.get(row.getMetricCode());
            if (def == null || def.getValueType() == null || def.getAggType() == null) {
                unknownCodes.add(row.getMetricCode());
                continue;
            }

            row.setMetricName(isBlank(def.getMetricName()) ? row.getMetricCode() : def.getMetricName());
            row.setDomainCode(def.getDomainCode());
            row.setValueType(def.getValueType().name());
            row.setAggType(def.getAggType().name());
            row.setUnit(def.getUnit());
            row.setScale(def.getScale() == null ? 2 : def.getScale());

            row.setStatTimeUtc(RegionTimeZones.toUtc(row.getStatTime(), zone));
            row.setEtlTimeUtc(RegionTimeZones.toUtc(row.getEtlTime(), zone));
            row.setProjectTz(zone.getId());

            MetricFactRow previous = byKey.get(row.businessKey());
            if (previous == null) {
                byKey.put(row.businessKey(), row);
                continue;
            }
            duplicates++;
            if (row.getEtlTime() != null
                    && (previous.getEtlTime() == null || row.getEtlTime().isAfter(previous.getEtlTime()))) {
                byKey.put(row.businessKey(), row);
            }
        }

        if (duplicates > 0) {
            logger.warn("[指标同步] {} 本次响应含 {} 个重复业务键，已按 etl_time 保留最新一条。"
                            + "契约要求业务键唯一，请与大数据团队核对",
                    projectCode, duplicates);
        }
        if (!unknownCodes.isEmpty()) {
            logger.warn("[指标同步] {} 跳过 {} 个未登记在 metric_def 的指标（本次不入库）：{}",
                    projectCode, unknownCodes.size(), unknownCodes);
        }

        return new Enriched(new ArrayList<>(byKey.values()), unknownCodes, maxEtlTime(byKey.values()));
    }

    private SyncOutcome fail(String projectCode, Grain grain, MetricSyncCursor cursor,
                             FetchResult fetch, String status, String message) {
        logger.error("[指标同步] {} {} {}", projectCode, grain, message);
        cursor.markFailed(status, message, LocalDateTime.now());
        cursorRepository.save(cursor);
        safeRefreshCoverage(projectCode, grain, fetch.truncatedDay());
        return new SyncOutcome(projectCode, grain, SyncTarget.DORIS_TO_MYSQL,
                fetch.rows().size(), 0, true, status, message);
    }

    /**
     * 到齐闸门刷新失败**不回滚已写入的数据**：数据本身是对的，
     * 而闸门失败的方向是"更保守"（保持未就绪 → 告警跳过评估），不会造成误报。
     */
    private void safeRefreshCoverage(String projectCode, Grain grain, LocalDate truncatedDay) {
        try {
            coverageService.refresh(projectCode, grain, truncatedDay);
        } catch (RuntimeException e) {
            logger.error("[指标同步] {} {} 到齐闸门刷新失败（数据已写入，仅影响评估闸门）：{}",
                    projectCode, grain, e.getMessage(), e);
        }
    }

    private static LocalDateTime maxEtlTime(Iterable<MetricFactRow> rows) {
        LocalDateTime max = null;
        for (MetricFactRow row : rows) {
            if (row.getEtlTime() != null && (max == null || row.getEtlTime().isAfter(max))) {
                max = row.getEtlTime();
            }
        }
        return max;
    }

    private static String newBatchId(String projectCode, Grain grain) {
        return projectCode + "-" + grain.name() + "-" + LocalDateTime.now().format(BATCH_STAMP)
                + "-" + UUID.randomUUID().toString().substring(0, 4);
    }

    private static boolean isBlank(String value) {
        return value == null || value.isBlank();
    }

    /** 一次拉取的结果。{@code truncatedDay} 非 null 表示真截断，且指出是哪一天。 */
    private record FetchResult(List<Map<String, Object>> rows, LocalDate truncatedDay) {
    }

    private record Enriched(List<MetricFactRow> rows,
                            Set<String> unknownMetricCodes,
                            LocalDateTime maxEtlTime) {
    }
}

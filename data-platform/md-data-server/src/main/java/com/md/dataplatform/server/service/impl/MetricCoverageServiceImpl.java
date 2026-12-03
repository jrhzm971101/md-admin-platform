package com.md.dataplatform.server.service.impl;

import com.md.dataplatform.model.metric.Grain;
import com.md.dataplatform.model.metric.MetricDayCoverage;
import com.md.dataplatform.server.client.MagicQueryResult;
import com.md.dataplatform.server.client.MetricFactRowMapper;
import com.md.dataplatform.server.client.RegionMagicClient;
import com.md.dataplatform.server.config.MetricSyncProperties;
import com.md.dataplatform.server.config.RegionRegistry;
import com.md.dataplatform.server.repository.DayAggregate;
import com.md.dataplatform.server.repository.MetricDayCoverageRepository;
import com.md.dataplatform.server.repository.MetricFactRepository;
import com.md.dataplatform.server.repository.UpstreamBatchRow;
import com.md.dataplatform.server.service.MetricCoverageService;
import com.md.dataplatform.server.util.DorisSqlBuilder;
import com.md.dataplatform.server.util.RegionTimeZones;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

import java.time.LocalDate;
import java.time.ZoneId;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeSet;

/**
 * 到齐闸门实现：把「上游自报的批次状态」与「本地实际数出来的行数」对齐，
 * 产出每个业务日的 {@code is_ready}。
 *
 * <p>两个数量必须都有，缺一不可：
 *
 * <ul>
 *   <li>只看上游状态 → 抓不到「上游说齐了，我们却只拉到一半」（截断、映射丢行）；</li>
 *   <li>只看本地行数 → 抓不到「上游根本没跑完」，因为本地"少"和"还没到"长得一样。</li>
 * </ul>
 *
 * <p>上游状态拉取失败时**保留上一次的镜像值**，不用空值覆盖：
 * 覆盖会把"上游其实齐了"误判成"没到齐"，让告警无故静默 —— 那是比误报更糟的失败方向。
 */
@Service
public class MetricCoverageServiceImpl implements MetricCoverageService {

    private static final Logger logger = LoggerFactory.getLogger(MetricCoverageServiceImpl.class);

    private final RegionMagicClient magicClient;
    private final RegionRegistry regionRegistry;
    private final MetricSyncProperties properties;
    private final MetricFactRepository factRepository;
    private final MetricDayCoverageRepository coverageRepository;

    public MetricCoverageServiceImpl(RegionMagicClient magicClient,
                                    RegionRegistry regionRegistry,
                                    MetricSyncProperties properties,
                                    MetricFactRepository factRepository,
                                    MetricDayCoverageRepository coverageRepository) {
        this.magicClient = magicClient;
        this.regionRegistry = regionRegistry;
        this.properties = properties;
        this.factRepository = factRepository;
        this.coverageRepository = coverageRepository;
    }

    @Override
    public void refresh(String projectCode, Grain grain, LocalDate truncatedDay) {
        ZoneId zone = regionRegistry.zone(projectCode);
        LocalDate today = RegionTimeZones.today(zone);
        LocalDate from = today.minusDays(Math.max(properties.getLookbackDays(), 0));

        Map<LocalDate, UpstreamBatchRow> upstream = fetchUpstreamBatches(projectCode, grain, from, today, zone);
        Map<LocalDate, DayAggregate> local = indexByDay(factRepository.aggregateByDay(projectCode, grain, from, today));

        // 取并集：上游提过的天（还没落数也要可见）+ 本地有数据的天（上游没登记也要可见）
        TreeSet<LocalDate> days = new TreeSet<>();
        days.addAll(upstream.keySet());
        days.addAll(local.keySet());

        int readyCount = 0;
        for (LocalDate day : days) {
            MetricDayCoverage coverage = coverageRepository.find(projectCode, grain, day)
                    .orElseGet(MetricDayCoverage::new);
            coverage.setProjectCode(projectCode);
            coverage.setGrain(grain);
            coverage.setStatDate(day);

            UpstreamBatchRow batch = upstream.get(day);
            if (batch != null) {
                coverage.setExpectedCnt(batch.expected());
                coverage.setLoadedCnt(batch.loaded());
                coverage.setUpstreamStatus(batch.status());
                coverage.setUpstreamBatchId(batch.batchId());
            }

            DayAggregate aggregate = local.get(day);
            coverage.setLocalCnt(aggregate == null ? 0 : aggregate.localCnt());
            coverage.setLocalDimRows(aggregate == null ? 0 : aggregate.localDimRows());
            coverage.setMaxEtlTime(aggregate == null ? null : aggregate.maxEtlTime());
            coverage.setFetchTruncated(truncatedDay != null && truncatedDay.equals(day));

            coverage.recompute();
            coverageRepository.save(coverage);
            if (coverage.isReady()) {
                readyCount++;
            }
        }

        int notReady = days.size() - readyCount;
        if (notReady > 0) {
            logger.warn("[到齐闸门] {} {} 共 {} 天，其中 {} 天未就绪（未就绪期间这些天的告警评估会被跳过）",
                    projectCode, grain, days.size(), notReady);
        } else {
            logger.info("[到齐闸门] {} {} 共 {} 天，全部就绪", projectCode, grain, days.size());
        }
    }

    @Override
    public MetricDayCoverage require(String projectCode, Grain grain, LocalDate statDate) {
        return coverageRepository.find(projectCode, grain, statDate)
                .orElseThrow(() -> new IllegalStateException(
                        "业务日 " + statDate + " 的到齐状态不存在（站点 " + projectCode + "，粒度 " + grain
                                + "）。告警评估必须先经过闸门：请确认同步任务已跑过一次。"));
    }

    @Override
    public List<MetricDayCoverage> list(String projectCode, Grain grain, LocalDate from, LocalDate to) {
        return coverageRepository.findRange(projectCode, grain, from, to);
    }

    /** 拉上游批次状态；失败只告警并返回空表（调用方保留旧镜像值）。 */
    private Map<LocalDate, UpstreamBatchRow> fetchUpstreamBatches(String projectCode, Grain grain,
                                                                  LocalDate from, LocalDate to, ZoneId zone) {
        Map<LocalDate, UpstreamBatchRow> byDay = new LinkedHashMap<>();
        String sql = DorisSqlBuilder.batchQuery(projectCode, grain, from, to, properties.getFetchLimit());
        MagicQueryResult result;
        try {
            result = magicClient.query(projectCode, sql);
        } catch (RuntimeException e) {
            logger.warn("[到齐闸门] {} {} 拉取上游批次状态失败，本次保留上一次镜像值：{}",
                    projectCode, grain, e.getMessage());
            return byDay;
        }

        for (Map<String, Object> raw : result.rows()) {
            LocalDate statDate = MetricFactRowMapper.toLocalDate(raw.get("stat_date"), "stat_date");
            byDay.put(statDate, new UpstreamBatchRow(
                    statDate,
                    MetricFactRowMapper.toText(raw.get("grain")),
                    MetricFactRowMapper.toText(raw.get("batch_id")),
                    MetricFactRowMapper.toText(raw.get("status")),
                    MetricFactRowMapper.toInteger(raw.get("expected_metric_cnt")),
                    MetricFactRowMapper.toInteger(raw.get("loaded_metric_cnt"))));
        }
        return byDay;
    }

    private static Map<LocalDate, DayAggregate> indexByDay(List<DayAggregate> aggregates) {
        Map<LocalDate, DayAggregate> byDay = new LinkedHashMap<>();
        for (DayAggregate aggregate : aggregates) {
            byDay.put(aggregate.statDate(), aggregate);
        }
        return byDay;
    }
}

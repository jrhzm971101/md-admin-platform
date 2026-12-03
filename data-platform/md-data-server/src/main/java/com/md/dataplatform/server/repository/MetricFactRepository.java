package com.md.dataplatform.server.repository;

import com.md.dataplatform.model.metric.Grain;
import com.md.dataplatform.model.metric.MetricFactRow;
import com.md.dataplatform.server.mapper.MetricFactMapper;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Repository;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

/**
 * 指标取值权威表读写（{@code metric_fact}）。
 *
 * <p><b>两条写入路径，语义不同，不要混用：</b>
 *
 * <ul>
 *   <li>{@link #upsertBatch} —— <b>增量</b>路径。只更新这次拿到的行，不删除任何东西。
 *       这是日常同步的主路径。</li>
 *   <li>{@link #replaceDay} —— <b>整日重建</b>路径。先删掉该 (站点, 粒度, 业务日) 的全部行再插入，
 *       与 Doris 侧"分区整体覆盖"语义对齐。只用于：首次装载、口径变更、修复、人工对账。</li>
 * </ul>
 *
 * <p>为什么增量路径**不能**用"先删整日再插入"：增量拉取只带回<i>变更过</i>的行，
 * 拿它去覆盖整天会把这一天其它没变的指标全部删掉 —— 一次"看起来成功"的同步
 * 就能把当天大部分指标抹掉，而告警会因为"没有数据"静默跳过（或更糟：报缺数）。
 *
 * <p>SQL 全部在 {@link MetricFactMapper}：本表既不按主键增删改查，也不止一种读取形态
 * （按日聚合、游标增量、走势序列），用 {@code BaseMapper} 只会把真正执行的 SQL 藏起来。
 * 这一层只放「把行交出去之前该做的判断」——空批不发起写、并列最新值要告警。
 */
@Repository
public class MetricFactRepository {

    private static final Logger logger = LoggerFactory.getLogger(MetricFactRepository.class);

    /** 游标为空时首次复制从这里开始：分批把全表搬过去，配合幂等的 _id 重复搬运无害。 */
    private static final LocalDateTime REPLICATION_EPOCH = LocalDateTime.of(1970, 1, 1, 0, 0);

    private final MetricFactMapper metricFactMapper;

    public MetricFactRepository(MetricFactMapper metricFactMapper) {
        this.metricFactMapper = metricFactMapper;
    }

    /** 增量 upsert；返回提交的行数（**不是** MySQL 的 affected rows —— 那个在 upsert 下语义会翻倍）。 */
    public int upsertBatch(List<MetricFactRow> rows) {
        if (rows.isEmpty()) {
            return 0;
        }
        metricFactMapper.upsertBatch(rows);
        return rows.size();
    }

    /** 整日重建：删 + 插。调用方必须开事务，否则中途失败会留下"删了没插"的空洞。 */
    public int replaceDay(String projectCode, Grain grain, LocalDate statDate, List<MetricFactRow> rows) {
        metricFactMapper.deleteDay(projectCode, grain, statDate);
        return upsertBatch(rows);
    }

    /**
     * 取自 {@code since} 起发生变化的行（链路②的输入）。
     *
     * <p>游标为空时退到 {@code 1970-01-01}：首次复制本来就是要把全表搬过去。
     */
    public List<MetricFactRow> findChangedSince(String projectCode, Grain grain,
                                                LocalDateTime since, int limit) {
        LocalDateTime from = since == null ? REPLICATION_EPOCH : since;
        return metricFactMapper.findChangedSince(projectCode, grain, from, limit);
    }

    public List<MetricFactRow> findByDay(String projectCode, Grain grain, LocalDate statDate) {
        return metricFactMapper.findByDay(projectCode, grain, statDate);
    }

    /** 按日汇总，供到齐闸门使用。 */
    public List<DayAggregate> aggregateByDay(String projectCode, Grain grain,
                                             LocalDate from, LocalDate to) {
        return metricFactMapper.aggregateByDay(projectCode, grain, from, to);
    }

    /**
     * 每个指标的最新未下钻取值。返回 key = metric_code，没有数据的指标不会出现在返回的 Map 里
     * （调用方据此区分「有值」与「还没同步」，不要用 0 或 null 顶替）。
     *
     * <p>并列时点已经在 SQL 里按 id 倒序排出确定的次序（取最后写入的那条），
     * 这里对并列再告警一次：并列通常意味着同一指标被两个粒度同时写入，是需要人去看的信号，
     * 不能安静地挑一条。
     */
    public Map<String, MetricLatestValue> findLatestValues(String projectCode) {
        Map<String, MetricLatestValue> latest = new LinkedHashMap<>();
        for (MetricLatestValue value : metricFactMapper.findLatestValues(projectCode)) {
            MetricLatestValue previous = latest.putIfAbsent(value.metricCode(), value);
            warnIfTiedLatest(previous, value);
        }
        return latest;
    }

    /** 某指标在权威层的最新业务日；没有任何数据时返回空。走势窗口的右端锚点。 */
    public Optional<LocalDate> findMaxStatDate(String projectCode, String metricCode) {
        return Optional.ofNullable(metricFactMapper.findMaxStatDate(projectCode, metricCode));
    }

    /** 某指标在 [from, to] 内全部未下钻原始行，供逐日聚合。 */
    public List<MetricSeriesRow> findSeriesRows(String projectCode, String metricCode,
                                                LocalDate from, LocalDate to) {
        return metricFactMapper.findSeriesRows(projectCode, metricCode, from, to);
    }

    private static void warnIfTiedLatest(MetricLatestValue previous, MetricLatestValue current) {
        if (previous == null) {
            return;
        }
        logger.warn("metric_fact 里指标 {} 存在并列的最新时点（{} 与 {}），已取 id 较大的那条；"
                        + "通常意味着同一指标被两个粒度同时写入，需要核对上游",
                current.metricCode(), previous.statTime(), current.statTime());
    }
}

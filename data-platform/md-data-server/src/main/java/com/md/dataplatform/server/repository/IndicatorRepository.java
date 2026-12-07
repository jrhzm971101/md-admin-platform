package com.md.dataplatform.server.repository;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.md.dataplatform.model.metric.CheckSource;
import com.md.dataplatform.model.metric.IndicatorKind;
import com.md.dataplatform.model.metric.LineageDirection;
import com.md.dataplatform.model.metric.MetricCheckLog;
import com.md.dataplatform.model.metric.MetricDef;
import com.md.dataplatform.model.metric.MetricLineage;
import com.md.dataplatform.model.metric.MetricTag;
import com.md.dataplatform.model.metric.MetricValueType;
import com.md.dataplatform.server.mapper.AlertRuleRefMapper;
import com.md.dataplatform.server.mapper.MetricCheckLogMapper;
import com.md.dataplatform.server.mapper.MetricDefMapper;
import com.md.dataplatform.server.mapper.MetricLineageMapper;
import com.md.dataplatform.server.mapper.MetricTagMapper;
import org.springframework.stereotype.Repository;

import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

/**
 * 指标字典的读写（页面侧 CRUD）。
 *
 * <p>与 {@link MetricDictRepository} 的分工：那个是同步链路专用的极窄投影（事实表 E 组冗余列），
 * 只读、字段固定、被高频调用；本类服务于指标字典页面，读全行、还要连标签与引用计数。
 * 两者共用 metric_def，但查询形态完全不同，不要为了少一个类把它们合并：
 * 合并后每加一个页面字段都会动到同步链路那条已经验收过的查询。
 *
 * <p>持久化走 MyBatis-Plus：单列自增主键的常规读写交给 {@code BaseMapper}，
 * 复合主键与联表计数这种「不合常规」的部分写在各自的 mapper 里。
 * 「编辑时哪些列不许写」不是靠这里少传一个字段来实现的，而是写在实体的字段策略上
 * （见 {@link MetricDef} 的字段说明）—— 少传字段是运气，字段策略是约束。
 *
 * <p>表结构与设计取舍见 docs/data/db/indicator_dict.md；DDL 见 docs/data/db/md_data.sql。
 */
@Repository
public class IndicatorRepository {

    /** 自动血缘节点的固定排序值与节点类型；人工登记的节点由数据团队自己排。 */
    private static final int AUTO_LINEAGE_SORT_NO = 1;
    private static final String VIEW_NODE_TYPE = "VIEW";

    private final MetricDefMapper metricDefMapper;
    private final MetricTagMapper metricTagMapper;
    private final MetricLineageMapper metricLineageMapper;
    private final MetricCheckLogMapper metricCheckLogMapper;
    private final AlertRuleRefMapper alertRuleRefMapper;

    public IndicatorRepository(MetricDefMapper metricDefMapper,
                               MetricTagMapper metricTagMapper,
                               MetricLineageMapper metricLineageMapper,
                               MetricCheckLogMapper metricCheckLogMapper,
                               AlertRuleRefMapper alertRuleRefMapper) {
        this.metricDefMapper = metricDefMapper;
        this.metricTagMapper = metricTagMapper;
        this.metricLineageMapper = metricLineageMapper;
        this.metricCheckLogMapper = metricCheckLogMapper;
        this.alertRuleRefMapper = alertRuleRefMapper;
    }

    public List<MetricDef> findByProject(String projectCode) {
        LambdaQueryWrapper<MetricDef> query = new LambdaQueryWrapper<MetricDef>()
                .eq(MetricDef::getProjectCode, projectCode)
                .orderByAsc(MetricDef::getId);
        List<MetricDef> rows = metricDefMapper.selectList(query);
        for (MetricDef row : rows) {
            fillKindIfMissing(row);
        }
        return rows;
    }

    public Optional<MetricDef> findById(long id) {
        MetricDef row = metricDefMapper.selectById(id);
        if (row != null) {
            fillKindIfMissing(row);
        }
        return Optional.ofNullable(row);
    }

    public boolean existsMetricCode(String projectCode, String metricCode) {
        LambdaQueryWrapper<MetricDef> query = new LambdaQueryWrapper<MetricDef>()
                .eq(MetricDef::getProjectCode, projectCode)
                .eq(MetricDef::getMetricCode, metricCode);
        return metricDefMapper.selectCount(query) > 0;
    }

    /** 新增指标，返回自增主键（MyBatis-Plus 插入后回填到实体上）。 */
    public long insert(MetricDef row) {
        metricDefMapper.insert(row);
        Long id = row.getId();
        if (id == null) {
            throw new IllegalStateException("metric_def 插入成功但拿不到自增主键，无法继续写标签与血缘");
        }
        return id;
    }

    public int update(MetricDef row) {
        return metricDefMapper.updateById(row);
    }

    public int deleteById(long id) {
        return metricDefMapper.deleteById(id);
    }

    /**
     * 清掉字典行自己的附属元数据（标签 / 血缘 / 自检日志）。
     *
     * <p>自检日志一并删除而不是留着审计：metric_def 的主键是自增且**不复用**的，
     * 留一堆指向已删除指标的日志只会在排查时把人带偏。
     * 调用方必须先删 metric_def 之外的引用检查，且整个过程放在一个事务里。
     */
    public void deleteOwnMetadata(long metricId) {
        deleteTags(metricId);
        deleteLineage(metricId);
        deleteCheckLogs(metricId);
    }

    public List<String> findTags(long metricId) {
        return metricTagMapper.findTagNames(metricId);
    }

    /** metric_id -> 标签列表。没有标签的指标不会出现在返回的 Map 里。 */
    public Map<Long, List<String>> findTagsByMetricIds(Collection<Long> metricIds) {
        if (metricIds == null || metricIds.isEmpty()) {
            return Map.of();
        }
        LambdaQueryWrapper<MetricTag> query = new LambdaQueryWrapper<MetricTag>()
                .in(MetricTag::getMetricId, metricIds)
                .orderByAsc(MetricTag::getMetricId)
                .orderByAsc(MetricTag::getTagName);
        return groupTags(metricTagMapper.selectList(query));
    }

    public void replaceTags(long metricId, List<String> tags) {
        deleteTags(metricId);
        if (tags == null || tags.isEmpty()) {
            return;
        }
        metricTagMapper.insertBatch(metricId, tags);
    }

    /** metric_id -> 引用它的启用规则 id 列表（升序）。没有引用时该 key 不存在。 */
    public Map<Long, List<Long>> findEnabledRuleIds(Collection<Long> metricIds) {
        if (metricIds == null || metricIds.isEmpty()) {
            return Map.of();
        }
        return groupRuleIds(alertRuleRefMapper.findEnabledRefs(metricIds));
    }

    public List<MetricLineage> findLineage(long metricId) {
        LambdaQueryWrapper<MetricLineage> query = new LambdaQueryWrapper<MetricLineage>()
                .eq(MetricLineage::getMetricId, metricId)
                .orderByAsc(MetricLineage::getDirection)
                .orderByAsc(MetricLineage::getSortNo)
                .orderByAsc(MetricLineage::getNode);
        return metricLineageMapper.selectList(query);
    }

    /**
     * 重建「上游=宽表」这一行自动血缘。
     *
     * <p>只动 node_type=VIEW 的行，人工登记的 ODS/DWD/APP 节点原样保留 ——
     * 平台确定知道的事实只有一条（值来自哪张宽表），其余的不能替数据团队猜。
     */
    public void replaceAutoLineage(long metricId, String srcTable) {
        LambdaQueryWrapper<MetricLineage> autoRows = new LambdaQueryWrapper<MetricLineage>()
                .eq(MetricLineage::getMetricId, metricId)
                .eq(MetricLineage::getDirection, LineageDirection.UPSTREAM)
                .eq(MetricLineage::getNodeType, VIEW_NODE_TYPE);
        metricLineageMapper.delete(autoRows);
        if (srcTable == null || srcTable.isBlank()) {
            return;
        }
        MetricLineage lineage = new MetricLineage();
        lineage.setMetricId(metricId);
        lineage.setDirection(LineageDirection.UPSTREAM);
        lineage.setNode(srcTable.trim());
        lineage.setNodeType(VIEW_NODE_TYPE);
        lineage.setSortNo(AUTO_LINEAGE_SORT_NO);
        metricLineageMapper.insert(lineage);
    }

    public void insertCheckLog(long metricId, String projectCode, CheckSource source,
                               boolean ok, String note, long costMillis, String checkedBy) {
        MetricCheckLog log = new MetricCheckLog();
        log.setMetricId(metricId);
        log.setProjectCode(projectCode);
        log.setSource(source);
        log.setOk(ok);
        log.setNote(note);
        log.setCostMs((int) Math.min(costMillis, Integer.MAX_VALUE));
        log.setCheckedBy(checkedBy);
        // checked_at 留给库里的默认值填：应用与库各自有钟，取一个来源比取两个容易对账
        metricCheckLogMapper.insert(log);
    }

    public Optional<MetricCheckLog> findLatestCheck(long metricId) {
        LambdaQueryWrapper<MetricCheckLog> query = new LambdaQueryWrapper<MetricCheckLog>()
                .eq(MetricCheckLog::getMetricId, metricId)
                .orderByDesc(MetricCheckLog::getId)
                .last("LIMIT 1");
        return metricCheckLogMapper.selectList(query).stream().findFirst();
    }

    private void deleteTags(long metricId) {
        LambdaQueryWrapper<MetricTag> query = new LambdaQueryWrapper<MetricTag>()
                .eq(MetricTag::getMetricId, metricId);
        metricTagMapper.delete(query);
    }

    private void deleteLineage(long metricId) {
        LambdaQueryWrapper<MetricLineage> query = new LambdaQueryWrapper<MetricLineage>()
                .eq(MetricLineage::getMetricId, metricId);
        metricLineageMapper.delete(query);
    }

    private void deleteCheckLogs(long metricId) {
        LambdaQueryWrapper<MetricCheckLog> query = new LambdaQueryWrapper<MetricCheckLog>()
                .eq(MetricCheckLog::getMetricId, metricId);
        metricCheckLogMapper.delete(query);
    }

    /** 按 metric_id 归组，保持查询给出的顺序（同组内已按标签名/规则 id 升序）。 */
    private static Map<Long, List<String>> groupTags(List<MetricTag> rows) {
        Map<Long, List<String>> grouped = new LinkedHashMap<>();
        for (MetricTag row : rows) {
            grouped.computeIfAbsent(row.getMetricId(), key -> new ArrayList<>()).add(row.getTagName());
        }
        return grouped;
    }

    private static Map<Long, List<Long>> groupRuleIds(List<MetricRuleRef> rows) {
        Map<Long, List<Long>> grouped = new LinkedHashMap<>();
        for (MetricRuleRef row : rows) {
            grouped.computeIfAbsent(row.metricId(), key -> new ArrayList<>()).add(row.ruleId());
        }
        return grouped;
    }

    /**
     * indicator_kind 是后加的列（既有库走 ALTER 升级）。值为空时按 value_type 兜一层，
     * 保证 STATE 指标不会在页面上被显示成「数值」。
     */
    private static void fillKindIfMissing(MetricDef row) {
        if (row.getIndicatorKind() != null) {
            return;
        }
        if (row.getValueType() == MetricValueType.STATE) {
            row.setIndicatorKind(IndicatorKind.STATE);
            return;
        }
        row.setIndicatorKind(IndicatorKind.NUMERIC);
    }
}

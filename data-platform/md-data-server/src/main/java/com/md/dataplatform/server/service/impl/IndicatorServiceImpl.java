package com.md.dataplatform.server.service.impl;

import com.md.admin.common.core.exception.BizException;
import com.md.dataplatform.model.metric.CheckSource;
import com.md.dataplatform.model.metric.Grain;
import com.md.dataplatform.model.metric.IndicatorKind;
import com.md.dataplatform.model.metric.IndicatorStatus;
import com.md.dataplatform.model.metric.IndicatorVisibility;
import com.md.dataplatform.model.metric.LineageDirection;
import com.md.dataplatform.model.metric.MetricAggType;
import com.md.dataplatform.model.metric.MetricCheckLog;
import com.md.dataplatform.model.metric.MetricDef;
import com.md.dataplatform.model.metric.MetricLineage;
import com.md.dataplatform.model.metric.MetricValueType;
import com.md.dataplatform.model.req.IndicatorSaveReq;
import com.md.dataplatform.model.rsp.IndicatorCheckRsp;
import com.md.dataplatform.model.rsp.IndicatorDetailRsp;
import com.md.dataplatform.model.rsp.IndicatorLineageRsp;
import com.md.dataplatform.model.rsp.IndicatorPointRsp;
import com.md.dataplatform.model.rsp.IndicatorRsp;
import com.md.dataplatform.server.config.MetricSyncProperties;
import com.md.dataplatform.server.repository.IndicatorRepository;
import com.md.dataplatform.server.repository.MetricFactRepository;
import com.md.dataplatform.server.repository.MetricLatestValue;
import com.md.dataplatform.server.repository.MetricSeriesRow;
import com.md.dataplatform.server.service.IndicatorService;
import com.md.dataplatform.server.util.IndicatorRules;
import com.md.dataplatform.server.util.MetricDailyAggregator;
import com.md.dataplatform.server.util.ProjectScope;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;

/**
 * 指标字典实现。
 *
 * <p>本类集中了「平台替用户猜的那部分」与「平台坚决不猜的那部分」：
 * <ul>
 *   <li>会推导：指标编码（从口径 SQL 路径的文件名）、值形态（从页面分类）、
 *       聚合语义（从分类 + 单位）、展示小数位、调度频率文案。全部集中在
 *       {@link IndicatorRules} / {@link MetricAggType#derive}，可单测；</li>
 *   <li>不推导：口径 SQL 正文（大数据团队维护，平台只读）、分子分母口径、
 *       血缘里除「值来自哪张宽表」以外的节点、领域归属 —— 猜错会把人带到错的方向，
 *       宁可留空并在页面上显示为空。</li>
 * </ul>
 */
@Service
public class IndicatorServiceImpl implements IndicatorService {

    private static final Logger logger = LoggerFactory.getLogger(IndicatorServiceImpl.class);

    /** 走势窗口长度。右端锚在「该指标最新有数据的业务日」，因此缺数的日不会把窗口整体拉走。 */
    private static final int SERIES_DAYS = 7;

    /** 自检说明落库长度上限，与 metric_check_log.note 的 VARCHAR(512) 对齐。 */
    private static final int NOTE_MAX_LENGTH = 512;

    private final IndicatorRepository indicatorRepository;
    private final IndicatorWriteService writeService;
    private final MetricFactRepository metricFactRepository;
    private final MetricSyncProperties syncProperties;

    public IndicatorServiceImpl(IndicatorRepository indicatorRepository,
                                IndicatorWriteService writeService,
                                MetricFactRepository metricFactRepository,
                                MetricSyncProperties syncProperties) {
        this.indicatorRepository = indicatorRepository;
        this.writeService = writeService;
        this.metricFactRepository = metricFactRepository;
        this.syncProperties = syncProperties;
    }

    @Override
    public List<IndicatorRsp> list(String projectCode) {
        String project = requireProject(projectCode);
        List<MetricDef> rows = indicatorRepository.findByProject(project);
        if (rows.isEmpty()) {
            return List.of();
        }
        List<Long> ids = rows.stream().map(MetricDef::getId).toList();
        Map<Long, List<String>> tags = indicatorRepository.findTagsByMetricIds(ids);
        Map<Long, List<Long>> ruleRefs = indicatorRepository.findEnabledRuleIds(ids);
        // 当前值一次性批量取，避免每条指标一条 SQL（几十条指标就是几十次往返）。
        Map<String, MetricLatestValue> latestValues = metricFactRepository.findLatestValues(project);

        List<IndicatorRsp> result = new ArrayList<>(rows.size());
        for (MetricDef row : rows) {
            result.add(toRsp(row,
                    tags.get(row.getId()),
                    ruleRefs.get(row.getId()),
                    latestValues.get(row.getMetricCode())));
        }
        return result;
    }

    @Override
    public IndicatorDetailRsp detail(long id, String projectCode) {
        String project = requireProject(projectCode);
        MetricDef row = requireInProject(id, project);
        List<Long> ruleIds = ruleIdsOf(id);
        MetricLatestValue latest = metricFactRepository.findLatestValues(project).get(row.getMetricCode());

        return new IndicatorDetailRsp(
                row.getId(), row.getMetricName(), nullToEmpty(row.getMetricDesc()), row.getIndicatorKind(), row.getGrain(),
                nullToEmpty(row.getFreqText()), row.getProjectCode(), nullToEmpty(row.getSrcTable()),
                nullToEmpty(row.getSrcSqlPath()), row.getStatus(), latestValue(latest),
                IndicatorRules.normalizeUnit(row.getUnit()), nullToEmpty(row.getOwnerCode()),
                indicatorRepository.findTags(id), row.getVisibility(), ruleIds.size(), row.getUpdatedAt(),
                buildSeries(project, row),
                ruleIds,
                sqlTextOf(row),
                buildLineage(id),
                buildLastCheck(id));
    }

    @Override
    public IndicatorRsp create(IndicatorSaveReq req, String headerProject) {
        String project = requireProject(ProjectScope.resolve(req.project(), headerProject));
        MetricDef draft = toNewRow(req, project, null);

        if (indicatorRepository.existsMetricCode(project, draft.getMetricCode())) {
            throw new BizException(409, "指标编码已存在：" + draft.getMetricCode() + "（站点 " + project
                    + "）。编码由「口径 SQL 路径」的文件名推导，请换一个脚本名，或直接编辑已有指标。");
        }

        long id = writeService.insertWithMetadata(draft, normalizeTags(req.tags()));
        logger.info("新增指标草稿: id={}, project={}, code={}, kind={}, grain={}",
                id, project, draft.getMetricCode(), draft.getIndicatorKind(), draft.getGrain());
        return requireRsp(id, project);
    }

    @Override
    public IndicatorRsp update(long id, IndicatorSaveReq req, String headerProject) {
        String project = requireProject(ProjectScope.resolve(req.project(), headerProject));
        MetricDef existing = requireInProject(id, project);
        MetricDef candidate = toNewRow(req, project, existing);

        List<Long> ruleIds = ruleIdsOf(id);
        if (!ruleIds.isEmpty()) {
            List<String> changed = changedValueSemantics(existing, candidate);
            if (!changed.isEmpty()) {
                throw new BizException(409, "指标「" + existing.getMetricName() + "」被 " + ruleIds.size()
                        + " 条启用规则引用（规则 ID: " + joinIds(ruleIds) + "），不允许修改："
                        + String.join("、", changed)
                        + "。这些字段会改变取值口径，改了会让引用的规则静默算错。"
                        + "请先在规则管理里解除引用，或改为新建一条指标。");
            }
        }

        // 宽表没变就不重建自动血缘，避免把人工登记的 ODS/DWD 节点连带重建。
        writeService.updateWithMetadata(candidate, normalizeTags(req.tags()),
                !Objects.equals(existing.getSrcTable(), candidate.getSrcTable()));
        logger.info("编辑指标: id={}, project={}, code={}", id, project, existing.getMetricCode());
        return requireRsp(id, project);
    }

    @Override
    public void delete(long id, String headerProject) {
        String project = requireProject(ProjectScope.resolve(null, headerProject));
        MetricDef row = requireInProject(id, project);

        List<Long> ruleIds = ruleIdsOf(id);
        if (!ruleIds.isEmpty()) {
            throw new BizException(409, "指标「" + row.getMetricName() + "」被 " + ruleIds.size()
                    + " 条启用规则引用（规则 ID: " + joinIds(ruleIds) + "）。"
                    + "删掉指标会让这些规则取不到值 —— 表现成「规则不再触发」而不是报错。"
                    + "请先在规则管理里解除引用。");
        }

        writeService.deleteWithMetadata(id);
        logger.info("删除指标: id={}, project={}, code={}", id, project, row.getMetricCode());
    }

    @Override
    public IndicatorCheckRsp check(long id, String headerProject, String operator) {
        String project = requireProject(ProjectScope.resolve(null, headerProject));
        MetricDef row = requireInProject(id, project);

        long startedAt = System.nanoTime();
        IndicatorCheckRsp result = evaluateReadiness(row);
        long costMillis = (System.nanoTime() - startedAt) / 1_000_000L;
        indicatorRepository.insertCheckLog(id, project, result.source(), result.ok(),
                truncate(result.note(), NOTE_MAX_LENGTH), costMillis, operator);
        logger.info("指标自检: id={}, code={}, ok={}, cost={}ms", id, row.getMetricCode(), result.ok(), costMillis);
        return result;
    }

    /**
     * 本地权威层就绪自检。**不请求远端**，因此结论里必须写清检查范围 ——
     * 只查了本地库却说「连通正常」，会让人误以为远端也通了。
     */
    private IndicatorCheckRsp evaluateReadiness(MetricDef row) {
        String scopeNote = "（本次只检查了本地权威层 metric_fact，未请求远端 Magic API）";

        if (row.getVisibility() != IndicatorVisibility.PUBLISHED) {
            return new IndicatorCheckRsp(false,
                    "字典状态为草稿（visibility=" + row.getVisibility()
                            + "），草稿不参与告警评估，因此没有可检查的链路。" + scopeNote,
                    CheckSource.LOCAL_CHAIN, LocalDateTime.now());
        }
        if (row.getStatus() == IndicatorStatus.OFFLINE) {
            return new IndicatorCheckRsp(false,
                    "字典状态为已下线（status=OFFLINE），该指标不参与评估。" + scopeNote,
                    CheckSource.LOCAL_CHAIN, LocalDateTime.now());
        }
        if (row.getStatus() == IndicatorStatus.PAUSED) {
            return new IndicatorCheckRsp(false,
                    "字典状态为暂停（status=PAUSED），暂停中的指标不参与评估，"
                            + "请先确认口径并把状态改回 ONLINE。" + scopeNote,
                    CheckSource.LOCAL_CHAIN, LocalDateTime.now());
        }

        MetricLatestValue latest = metricFactRepository.findLatestValues(row.getProjectCode())
                .get(row.getMetricCode());
        if (latest == null) {
            return new IndicatorCheckRsp(false,
                    "本地权威层没有任何该指标的数据。请依次确认：① 同步任务①是否已覆盖这条指标"
                            + "（字典编码 " + row.getMetricCode() + " 必须与远端 Doris 的 metric_code 完全一致）；"
                            + "② 上游是否已供数。缺数不等于值为 0，因此不会按 0 参与评估。" + scopeNote,
                    CheckSource.LOCAL_CHAIN, LocalDateTime.now());
        }
        if (latest.statTimeUtc() == null) {
            return new IndicatorCheckRsp(false,
                    "最新数据点（业务日 " + latest.statDate() + "）缺少 UTC 换算列 stat_time_utc，"
                            + "无法判断新鲜度 —— stat_time 是区域本地时间，直接和服务器时间相减会跨时区算错。"
                            + "这属于同步链路问题，请检查同步任务①是否在写 D 组列。" + scopeNote,
                    CheckSource.LOCAL_CHAIN, LocalDateTime.now());
        }

        Duration staleAfter = syncProperties.policyFor(row.getGrain()).getStaleAfter();
        Duration age = Duration.between(latest.statTimeUtc().toInstant(ZoneOffset.UTC), Instant.now());
        if (age.compareTo(staleAfter) > 0) {
            return new IndicatorCheckRsp(false,
                    "数据已过期：最新数据点 " + latest.statTimeUtc() + "(UTC) 距今 " + humanize(age)
                            + "，超过 " + row.getGrain() + " 粒度的新鲜度阈值 " + humanize(staleAfter)
                            + "。按约定，过期数据不参与告警评估 —— 拿旧值比阈值会静默算出错误的告警结论。" + scopeNote,
                    CheckSource.LOCAL_CHAIN, LocalDateTime.now());
        }

        return new IndicatorCheckRsp(true,
                "本地权威层就绪：最新业务日 " + latest.statDate() + "，数据时点 " + latest.statTimeUtc()
                        + "(UTC)，距今 " + humanize(age) + "，未超过 " + row.getGrain()
                        + " 的新鲜度阈值 " + humanize(staleAfter) + "。" + scopeNote,
                CheckSource.LOCAL_CHAIN, LocalDateTime.now());
    }

    private List<IndicatorPointRsp> buildSeries(String project, MetricDef row) {
        if (row.getValueType() == MetricValueType.STATE) {
            // 状态型没有数值序列，返回空列表而不是编一条折线出来。
            return List.of();
        }
        if (row.getGrain() == null) {
            logger.warn("指标 {} 的 grain 为空，无法确定走势窗口，返回空序列", row.getMetricCode());
            return List.of();
        }
        Optional<LocalDate> rightEdge = metricFactRepository.findMaxStatDate(project, row.getMetricCode());
        if (rightEdge.isEmpty()) {
            return List.of();
        }
        LocalDate to = rightEdge.get();
        LocalDate from = to.minusDays(SERIES_DAYS - 1L);
        List<MetricSeriesRow> rows = metricFactRepository.findSeriesRows(
                project, row.getMetricCode(), from, to);
        MetricDailyAggregator.DailySeries series = MetricDailyAggregator.daily(rows, row.getAggType());
        if (!series.notes().isEmpty()) {
            logger.warn("指标 {} 走势聚合跳过部分日期: {}", row.getMetricCode(), series.notes());
        }
        return series.points();
    }

    private IndicatorLineageRsp buildLineage(long metricId) {
        List<String> upstream = new ArrayList<>();
        List<String> downstream = new ArrayList<>();
        for (MetricLineage node : indicatorRepository.findLineage(metricId)) {
            if (node.getDirection() == LineageDirection.UPSTREAM) {
                upstream.add(node.getNode());
            } else if (node.getDirection() == LineageDirection.DOWNSTREAM) {
                downstream.add(node.getNode());
            }
        }
        return new IndicatorLineageRsp(upstream, downstream);
    }

    private IndicatorCheckRsp buildLastCheck(long metricId) {
        Optional<MetricCheckLog> latest = indicatorRepository.findLatestCheck(metricId);
        if (latest.isEmpty()) {
            return new IndicatorCheckRsp(false,
                    "尚无自检记录。点「立即自检」检查本地权威层是否已就绪（该检查不请求远端）。",
                    CheckSource.LOCAL_CHAIN, null);
        }
        MetricCheckLog row = latest.get();
        // ok 列可空，构造参数是 boolean：用 Boolean.TRUE.equals 而不是直接拆箱，
        // 否则库里出现 NULL 时抛 NPE，页面看到的是 500 而不是「这条自检没通过」。
        boolean ok = Boolean.TRUE.equals(row.getOk());
        return new IndicatorCheckRsp(ok, nullToEmpty(row.getNote()), row.getSource(), row.getCheckedAt());
    }

    private String sqlTextOf(MetricDef row) {
        if (row.getSqlText() != null && !row.getSqlText().isBlank()) {
            return row.getSqlText();
        }
        return "（口径 SQL 正文尚未登记。真 SQL 由大数据团队按 " + nullToEmpty(row.getSrcSqlPath())
                + " 回填；平台不生成口径。）";
    }

    private IndicatorRsp requireRsp(long id, String project) {
        MetricDef row = requireInProject(id, project);
        MetricLatestValue latest = metricFactRepository.findLatestValues(project).get(row.getMetricCode());
        return toRsp(row, indicatorRepository.findTags(id), ruleIdsOf(id), latest);
    }

    private static IndicatorRsp toRsp(MetricDef row, List<String> tags, List<Long> ruleIds,
                                      MetricLatestValue latest) {
        return new IndicatorRsp(row.getId(), row.getMetricName(), nullToEmpty(row.getMetricDesc()),
                row.getIndicatorKind(), row.getGrain(), nullToEmpty(row.getFreqText()), row.getProjectCode(),
                nullToEmpty(row.getSrcTable()), nullToEmpty(row.getSrcSqlPath()), row.getStatus(),
                latestValue(latest), IndicatorRules.normalizeUnit(row.getUnit()),
                nullToEmpty(row.getOwnerCode()), tags == null ? List.of() : tags, row.getVisibility(),
                ruleIds == null ? 0 : ruleIds.size(), row.getUpdatedAt());
    }

    /** 当前值：状态型给编码字符串，数值型给 BigDecimal，没数据给 null（页面显示「—」，不是 0）。 */
    private static Object latestValue(MetricLatestValue latest) {
        if (latest == null) {
            return null;
        }
        return latest.valueCode() != null ? latest.valueCode() : latest.valueNum();
    }

    private List<Long> ruleIdsOf(long metricId) {
        return indicatorRepository.findEnabledRuleIds(List.of(metricId)).getOrDefault(metricId, List.of());
    }

    /**
     * 找出会改变「取值语义」的字段变化。
     *
     * <p>名称、说明、负责团队、标签不在其中：它们不影响取值，改错字没必要逼用户去解绑规则。
     */
    private static List<String> changedValueSemantics(MetricDef before, MetricDef after) {
        List<String> changed = new ArrayList<>();
        if (before.getIndicatorKind() != after.getIndicatorKind()) {
            changed.add("类型");
        }
        if (before.getValueType() != after.getValueType()) {
            changed.add("值形态");
        }
        if (before.getAggType() != after.getAggType()) {
            changed.add("聚合语义");
        }
        if (before.getGrain() != after.getGrain()) {
            changed.add("更新粒度");
        }
        if (!Objects.equals(IndicatorRules.normalizeUnit(before.getUnit()),
                IndicatorRules.normalizeUnit(after.getUnit()))) {
            changed.add("单位");
        }
        if (!Objects.equals(nullToEmpty(before.getSrcTable()), nullToEmpty(after.getSrcTable()))) {
            changed.add("宽表");
        }
        if (!Objects.equals(nullToEmpty(before.getSrcSqlPath()), nullToEmpty(after.getSrcSqlPath()))) {
            changed.add("口径 SQL 路径");
        }
        return changed;
    }

    /**
     * 组装落库行。
     *
     * @param existing 编辑时为原行（保留 metric_code 与 sql_text），新增时为 null
     */
    private static MetricDef toNewRow(IndicatorSaveReq req, String project, MetricDef existing) {
        IndicatorKind kind = requireKind(req.type());
        Grain grain = requireGrain(req.granularity());
        String metricName = requireText(req.name(), "指标名称", 128);
        String srcTable = requireText(req.table(), "宽表", 128);
        String sqlPath = requireText(req.sql(), "口径 SQL 路径", 255);

        String metricCode;
        if (existing == null) {
            metricCode = requireMetricCode(sqlPath);
        } else {
            requireSameMetricCode(existing, sqlPath);
            metricCode = existing.getMetricCode();
        }

        // 状态型指标的取值来自 metric_state_enum，没有单位可言，统一存空串避免页面出现 "null"。
        String unit = IndicatorRules.normalizeUnit(req.unit());
        if (kind == IndicatorKind.STATE) {
            unit = "";
        }

        MetricDef row = new MetricDef();
        row.setId(existing == null ? null : existing.getId());
        row.setProjectCode(project);
        row.setMetricCode(metricCode);
        row.setMetricName(metricName);
        row.setMetricDesc(trimToNull(req.desc()));
        row.setIndicatorKind(kind);
        row.setValueType(MetricValueType.of(kind));
        row.setAggType(MetricAggType.derive(kind, unit));
        row.setGrain(grain);
        row.setFreqText(IndicatorRules.freqTextOf(grain));
        row.setUnit(unit);
        row.setScale(IndicatorRules.scaleOf(kind, unit));
        // 分子分母口径由大数据团队按口径填，平台不推导：新增留空，编辑沿用原值
        row.setNumeratorDesc(existing == null ? null : existing.getNumeratorDesc());
        row.setDenominatorDesc(existing == null ? null : existing.getDenominatorDesc());
        row.setSrcTable(srcTable);
        row.setSrcSqlPath(sqlPath);
        // 口径 SQL 正文与 metric_code / project_code 一样，被实体上的字段策略挡在 UPDATE 之外；
        // 这里带上原值是为了「交给写入层的那一行是完整的」，不是靠它来保护
        row.setSqlText(existing == null ? null : existing.getSqlText());
        row.setOwnerCode(trimToNull(req.owner()));
        row.setVisibility(existing == null ? IndicatorVisibility.DRAFT : existing.getVisibility());
        row.setStatus(existing == null ? IndicatorStatus.PAUSED : existing.getStatus());
        return row;
    }

    private MetricDef requireInProject(long id, String project) {
        MetricDef row = indicatorRepository.findById(id)
                .orElseThrow(() -> new BizException(404, "指标不存在：#" + id));
        if (!Objects.equals(row.getProjectCode(), project)) {
            // 刻意用 404 而不是 403：不暴露别的站点存在哪些指标。
            throw new BizException(404, "指标不存在：#" + id + "（站点 " + project + "）");
        }
        return row;
    }

    private static String requireProject(String projectCode) {
        if (projectCode == null || projectCode.isBlank()) {
            throw new BizException(400, "缺少站点标识：请带 X-Project 请求头，或用 ?project= 指定站点");
        }
        return projectCode.trim();
    }

    private static IndicatorKind requireKind(String type) {
        IndicatorKind kind = IndicatorKind.parse(type);
        if (kind == null) {
            throw new BizException(400, "非法类型：" + type + "（期望 NUMERIC / STATE / STATISTICAL）");
        }
        return kind;
    }

    private static Grain requireGrain(String granularity) {
        Grain grain = Grain.parse(granularity);
        if (grain == null) {
            throw new BizException(400, "非法粒度：" + granularity + "（期望 REALTIME / HOURLY / DAILY）");
        }
        return grain;
    }

    private static String requireMetricCode(String sqlPath) {
        String code = IndicatorRules.deriveMetricCode(sqlPath);
        if (code == null) {
            throw new BizException(400, "无法从「口径 SQL 路径」推导指标编码：" + sqlPath
                    + "。请填成带脚本名的路径，例如 etl/ug/reg_success_rate.sql"
                    + "（编码取文件名去 .sql，只允许小写字母开头、后接小写字母/数字/下划线）。");
        }
        return code;
    }

    /**
     * 编辑时校验：新路径推导出的编码必须与原编码一致。维持不变式
     * {@code metric_code == derive(src_sql_path)}。
     *
     * <p>允许换目录（文件名不变 → 编码不变），不允许把指标指向另一个脚本。原因是
     * metric_code 是与大数据团队的契约键，同步链路按它取数；而列表/详情接口都不返回
     * metric_code（页面也没有这一列），所以「只改 src_sql_path、保留旧编码」造成的分歧
     * 在页面上完全看不出来 —— 看页面的人会去读一个与真实取数无关的脚本，白查一轮。
     */
    private static void requireSameMetricCode(MetricDef existing, String sqlPath) {
        String derived = IndicatorRules.deriveMetricCode(sqlPath);
        if (Objects.equals(derived, existing.getMetricCode())) {
            return;
        }
        if (derived == null) {
            throw new BizException(400, "无法从「口径 SQL 路径」推导指标编码：" + sqlPath
                    + "。请填成带脚本名的路径，例如 etl/ug/" + existing.getMetricCode() + ".sql"
                    + "（编辑允许换目录，但不允许换脚本名）。");
        }
        throw new BizException(400, "口径 SQL 路径指向了另一个脚本：" + sqlPath + " → 编码 " + derived
                + "，而本指标的编码是 " + existing.getMetricCode()
                + "。指标编码是与大数据团队的契约键，同步链路按它取数，不能通过编辑更换："
                + "请把脚本名保留为 " + existing.getMetricCode() + ".sql（可以换目录），或改为新建一条指标。");
    }

    private static String requireText(String value, String label, int maxLength) {
        String trimmed = trimToNull(value);
        if (trimmed == null) {
            throw new BizException(400, label + "不能为空");
        }
        if (trimmed.length() > maxLength) {
            throw new BizException(400, label + "过长，最多 " + maxLength + " 个字符");
        }
        return trimmed;
    }

    /** 标签去重（保留首次出现顺序）并丢掉空串，避免页面上出现空白 chip。 */
    private static List<String> normalizeTags(List<String> tags) {
        if (tags == null || tags.isEmpty()) {
            return List.of();
        }
        LinkedHashSet<String> unique = new LinkedHashSet<>();
        for (String tag : tags) {
            String trimmed = trimToNull(tag);
            if (trimmed != null) {
                unique.add(trimmed.length() > 32 ? trimmed.substring(0, 32) : trimmed);
            }
        }
        return List.copyOf(unique);
    }

    private static String joinIds(List<Long> ids) {
        return String.join("、", ids.stream().map(String::valueOf).toList());
    }

    private static String humanize(Duration duration) {
        long minutes = Math.max(duration.toMinutes(), 0);
        if (minutes < 60) {
            return minutes + " 分钟";
        }
        long hours = minutes / 60;
        if (hours < 24) {
            return minutes % 60 == 0 ? hours + " 小时" : hours + " 小时 " + (minutes % 60) + " 分";
        }
        return (hours % 24) == 0
                ? (hours / 24) + " 天"
                : (hours / 24) + " 天 " + (hours % 24) + " 小时";
    }

    private static String truncate(String text, int maxLength) {
        if (text == null) {
            return "";
        }
        return text.length() <= maxLength ? text : text.substring(0, maxLength);
    }

    private static String nullToEmpty(String value) {
        return value == null ? "" : value;
    }

    private static String trimToNull(String value) {
        if (value == null) {
            return null;
        }
        String trimmed = value.trim();
        return trimmed.isEmpty() ? null : trimmed;
    }
}

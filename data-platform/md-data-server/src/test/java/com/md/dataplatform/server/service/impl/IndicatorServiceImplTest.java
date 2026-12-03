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
import com.md.dataplatform.model.rsp.IndicatorRsp;
import com.md.dataplatform.server.config.MetricSyncProperties;
import com.md.dataplatform.server.repository.IndicatorRepository;
import com.md.dataplatform.server.repository.MetricFactRepository;
import com.md.dataplatform.server.repository.MetricLatestValue;
import com.md.dataplatform.server.repository.MetricSeriesRow;
import com.md.dataplatform.server.util.IndicatorRules;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.LocalTime;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyBoolean;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * 指标字典服务测试。
 *
 * <p>覆盖三类东西：① 取值来源拼接（当前值/标签/引用数）；② 三道保护（站点、重复编码、删改保护）；
 * ③ 自检结论在每种链路状态下的措辞与 ok 值 —— 自检的 ok **不能**在没真查的时候为 true。
 */
class IndicatorServiceImplTest {

    private static final String PROJECT = "MTN-Uganda";
    private static final String CODE = "reg_success_rate";
    private static final LocalDate BIZ_DATE = LocalDate.of(2026, 9, 21);

    private IndicatorRepository indicatorRepository;
    private IndicatorWriteService writeService;
    private MetricFactRepository metricFactRepository;
    private IndicatorServiceImpl service;

    @BeforeEach
    void setUp() {
        indicatorRepository = mock(IndicatorRepository.class);
        writeService = mock(IndicatorWriteService.class);
        metricFactRepository = mock(MetricFactRepository.class);

        MetricSyncProperties properties = new MetricSyncProperties();
        for (Grain grain : Grain.values()) {
            MetricSyncProperties.GrainPolicy policy = new MetricSyncProperties.GrainPolicy();
            policy.setStaleAfter(grain == Grain.DAILY ? Duration.ofHours(26) : Duration.ofMinutes(5));
            properties.getGrains().put(grain.name(), policy);
        }
        service = new IndicatorServiceImpl(indicatorRepository, writeService, metricFactRepository, properties);
    }

    /* ---------------- 列表 ---------------- */

    @Test
    @DisplayName("列表把当前值、标签、引用数拼到字典行上")
    void listAssemblesValueTagsAndRuleCount() {
        when(indicatorRepository.findByProject(PROJECT)).thenReturn(List.of(numericRow(1L, CODE)));
        when(indicatorRepository.findTagsByMetricIds(any())).thenReturn(Map.of(1L, List.of("核心", "漏斗")));
        when(indicatorRepository.findEnabledRuleIds(any())).thenReturn(Map.of(1L, List.of(11L, 12L)));
        when(metricFactRepository.findLatestValues(PROJECT))
                .thenReturn(Map.of(CODE, latest(new BigDecimal("98.5"), null, Duration.ofHours(1))));

        List<IndicatorRsp> list = service.list(PROJECT);

        assertThat(list).hasSize(1);
        IndicatorRsp rsp = list.get(0);
        assertThat(rsp.baseValue()).isEqualTo(new BigDecimal("98.5"));
        assertThat(rsp.tags()).containsExactly("核心", "漏斗");
        assertThat(rsp.ruleCount()).isEqualTo(2);
        assertThat(rsp.type()).isEqualTo(IndicatorKind.NUMERIC);
        assertThat(rsp.granularity()).isEqualTo(Grain.DAILY);
        assertThat(rsp.status()).isEqualTo(IndicatorStatus.ONLINE);
        assertThat(rsp.visibility()).isEqualTo(IndicatorVisibility.PUBLISHED);
    }

    @Test
    @DisplayName("没有取值时 baseValue 为 null，不能写成 0")
    void listKeepsMissingValueNull() {
        when(indicatorRepository.findByProject(PROJECT)).thenReturn(List.of(numericRow(1L, CODE)));
        when(metricFactRepository.findLatestValues(PROJECT)).thenReturn(Map.of());

        assertThat(service.list(PROJECT).get(0).baseValue()).isNull();
    }

    @Test
    @DisplayName("状态型指标的当前值是枚举编码字符串")
    void stateMetricValueIsCode() {
        when(indicatorRepository.findByProject(PROJECT))
                .thenReturn(List.of(stateRow(2L, "momo_channel", Grain.REALTIME)));
        when(metricFactRepository.findLatestValues(PROJECT))
                .thenReturn(Map.of("momo_channel",
                        latest(null, "NORMAL", Duration.ofMinutes(1))));

        IndicatorRsp rsp = service.list(PROJECT).get(0);

        assertThat(rsp.baseValue()).isEqualTo("NORMAL");
        assertThat(rsp.type()).isEqualTo(IndicatorKind.STATE);
        assertThat(rsp.unit()).isEmpty();
    }

    @Test
    @DisplayName("没有站点标识直接 400，不做「全站点」兜底")
    void listRequiresProject() {
        assertThatThrownBy(() -> service.list("  "))
                .isInstanceOf(BizException.class)
                .hasMessageContaining("缺少站点标识");
    }

    /* ---------------- 详情 ---------------- */

    @Test
    @DisplayName("详情：不属于本站点的指标一律 404，不泄露别的站点有哪些指标")
    void detailRejectsCrossProjectAccess() {
        when(indicatorRepository.findById(1L))
                .thenReturn(Optional.of(numericRow(1L, CODE)));

        assertThatThrownBy(() -> service.detail(1L, "MTN-Ghana"))
                .isInstanceOf(BizException.class)
                .extracting(e -> ((BizException) e).getCode())
                .isEqualTo(404);
    }

    @Test
    @DisplayName("详情：指标不存在时 404")
    void detailNotFound() {
        when(indicatorRepository.findById(404L)).thenReturn(Optional.empty());

        assertThatThrownBy(() -> service.detail(404L, PROJECT))
                .isInstanceOf(BizException.class)
                .hasMessageContaining("不存在");
    }

    @Test
    @DisplayName("状态型指标不返回走势（没有数值序列，不能编一条折线）")
    void detailStateMetricHasNoSeries() {
        when(indicatorRepository.findById(2L)).thenReturn(Optional.of(stateRow(2L, "momo_channel", Grain.REALTIME)));

        IndicatorDetailRsp detail = service.detail(2L, PROJECT);

        assertThat(detail.series()).isEmpty();
        // 状态型连查都不该查事实表
        verify(metricFactRepository, never()).findMaxStatDate(any(), any());
    }

    @Test
    @DisplayName("详情：走势来自权威层原始行的逐日聚合（SUM 型按日相加）")
    void detailSeriesComesFromFactAggregation() {
        LocalDate d1 = BIZ_DATE.minusDays(1);
        when(indicatorRepository.findById(1L)).thenReturn(Optional.of(sumRow(1L, CODE)));
        when(metricFactRepository.findLatestValues(PROJECT))
                .thenReturn(Map.of(CODE, latest(new BigDecimal("98.5"), null, Duration.ofHours(1))));
        when(metricFactRepository.findMaxStatDate(PROJECT, CODE)).thenReturn(Optional.of(BIZ_DATE));
        when(metricFactRepository.findSeriesRows(PROJECT, CODE, BIZ_DATE.minusDays(6), BIZ_DATE))
                .thenReturn(List.of(
                        new MetricSeriesRow(d1, LocalDateTime.of(d1, LocalTime.of(1, 0)), new BigDecimal("10"), null, null),
                        new MetricSeriesRow(d1, LocalDateTime.of(d1, LocalTime.of(2, 0)), new BigDecimal("15"), null, null),
                        new MetricSeriesRow(BIZ_DATE, LocalDateTime.of(BIZ_DATE, LocalTime.of(1, 0)), new BigDecimal("7"), null, null)));

        IndicatorDetailRsp detail = service.detail(1L, PROJECT);

        assertThat(detail.series()).hasSize(2);
        assertThat(detail.series().get(0).at()).isEqualTo(d1.toString());
        assertThat(detail.series().get(0).value()).isEqualByComparingTo("25");
        assertThat(detail.series().get(1).value()).isEqualByComparingTo("7");
    }

    @Test
    @DisplayName("详情：lastCheck 永不为 null —— 前端会直接读 lastCheck.ok")
    void detailLastCheckNeverNull() {
        when(indicatorRepository.findById(1L)).thenReturn(Optional.of(numericRow(1L, CODE)));
        when(indicatorRepository.findLatestCheck(1L)).thenReturn(Optional.empty());

        IndicatorDetailRsp detail = service.detail(1L, PROJECT);

        assertThat(detail.lastCheck()).isNotNull();
        assertThat(detail.lastCheck().ok()).isFalse();
        assertThat(detail.lastCheck().at()).isNull();
        assertThat(detail.lastCheck().note()).contains("尚无自检记录");
    }

    @Test
    @DisplayName("详情：血缘上游至少含该指标的宽表（由 metric_lineage 提供）")
    void detailLineage() {
        when(indicatorRepository.findById(1L)).thenReturn(Optional.of(numericRow(1L, CODE)));
        MetricLineage lineage = new MetricLineage();
        lineage.setDirection(LineageDirection.UPSTREAM);
        lineage.setNode("mfs_lending_api_v101_vw");
        lineage.setNodeType("VIEW");
        lineage.setSortNo(1);
        when(indicatorRepository.findLineage(1L)).thenReturn(List.of(lineage));

        IndicatorDetailRsp detail = service.detail(1L, PROJECT);

        assertThat(detail.lineage().upstream()).containsExactly("mfs_lending_api_v101_vw");
        assertThat(detail.lineage().downstream()).isEmpty();
    }

    /* ---------------- 新增 ---------------- */

    @Test
    @DisplayName("新增：落库即草稿 + 暂停，值形态/聚合语义/频率/小数位由平台推导")
    void createAppliesDraftDefaults() {
        when(indicatorRepository.existsMetricCode(PROJECT, CODE)).thenReturn(false);
        when(writeService.insertWithMetadata(any(), any())).thenReturn(99L);
        when(indicatorRepository.findById(99L)).thenReturn(Optional.of(numericRow(99L, CODE)));

        service.create(req("新客opt-in注册成功率", "NUMERIC", "DAILY", "%", "etl/ug/reg_success_rate.sql"), PROJECT);

        org.mockito.ArgumentCaptor<MetricDef> captor =
                org.mockito.ArgumentCaptor.forClass(MetricDef.class);
        verify(writeService).insertWithMetadata(captor.capture(), any());
        MetricDef inserted = captor.getValue();

        assertThat(inserted.getMetricCode()).isEqualTo(CODE);
        assertThat(inserted.getVisibility()).isEqualTo(IndicatorVisibility.DRAFT);
        assertThat(inserted.getStatus()).isEqualTo(IndicatorStatus.PAUSED);
        assertThat(inserted.getValueType()).isEqualTo(MetricValueType.NUMBER);
        assertThat(inserted.getAggType()).isEqualTo(MetricAggType.RATIO);
        assertThat(inserted.getFreqText()).isEqualTo("每日08:00");
        assertThat(inserted.getScale()).isEqualTo(2);
    }

    @Test
    @DisplayName("新增：标签去重并丢掉空串")
    void createNormalizesTags() {
        when(writeService.insertWithMetadata(any(), any())).thenReturn(99L);
        when(indicatorRepository.findById(99L)).thenReturn(Optional.of(numericRow(99L, CODE)));

        IndicatorSaveReq req = new IndicatorSaveReq("注册成功率", "说明", "NUMERIC", "DAILY",
                PROJECT, "mfs_lending_api_v101_vw", "etl/ug/reg_success_rate.sql", "%", "运营",
                List.of("漏斗", "漏斗", " ", "核心"));

        service.create(req, PROJECT);

        verify(writeService).insertWithMetadata(any(), eq(List.of("漏斗", "核心")));
    }

    @Test
    @DisplayName("新增：编码已存在时 409 并说明编码是怎么来的")
    void createRejectsDuplicateCode() {
        when(indicatorRepository.existsMetricCode(PROJECT, CODE)).thenReturn(true);

        assertThatThrownBy(() -> service.create(
                req("注册成功率", "NUMERIC", "DAILY", "%", "etl/ug/reg_success_rate.sql"), PROJECT))
                .isInstanceOf(BizException.class)
                .hasMessageContaining("指标编码已存在")
                .hasMessageContaining(CODE);
        verify(writeService, never()).insertWithMetadata(any(), any());
    }

    @Test
    @DisplayName("新增：口径 SQL 路径推导不出编码时 400，不生成占位编码")
    void createRejectsUndeivableMetricCode() {
        assertThatThrownBy(() -> service.create(
                req("注册成功率", "NUMERIC", "DAILY", "%", "etl/ug/"), PROJECT))
                .isInstanceOf(BizException.class)
                .hasMessageContaining("无法从「口径 SQL 路径」推导指标编码");
        verify(writeService, never()).insertWithMetadata(any(), any());
    }

    @Test
    @DisplayName("新增：请求体站点与 X-Project 不一致时 400（跨站点写入是这里最严重的错误）")
    void createRejectsProjectMismatch() {
        IndicatorSaveReq req = new IndicatorSaveReq("注册成功率", "说明", "NUMERIC", "DAILY",
                "MTN-Ghana", "mfs_lending_api_v101_vw_gh", "etl/gh/reg_success_rate.sql", "%", "运营", List.of());

        assertThatThrownBy(() -> service.create(req, PROJECT))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining("站点标识不一致");
        verify(writeService, never()).insertWithMetadata(any(), any());
    }

    @Test
    @DisplayName("新增：非法类型/粒度报 400 并列出可选值")
    void createRejectsInvalidEnums() {
        assertThatThrownBy(() -> service.create(
                req("注册成功率", "PERCENT", "DAILY", "%", "etl/ug/reg_success_rate.sql"), PROJECT))
                .isInstanceOf(BizException.class)
                .hasMessageContaining("非法类型")
                .hasMessageContaining("NUMERIC / STATE / STATISTICAL");

        assertThatThrownBy(() -> service.create(
                req("注册成功率", "NUMERIC", "MINUTELY", "%", "etl/ug/reg_success_rate.sql"), PROJECT))
                .isInstanceOf(BizException.class)
                .hasMessageContaining("非法粒度")
                .hasMessageContaining("REALTIME / HOURLY / DAILY");
    }

    @Test
    @DisplayName("新增：状态型指标强制清空单位（取值是枚举编码，没有单位可言）")
    void createClearsUnitForStateMetric() {
        when(writeService.insertWithMetadata(any(), any())).thenReturn(99L);
        when(indicatorRepository.findById(99L)).thenReturn(Optional.of(stateRow(99L, "momo_channel", Grain.REALTIME)));

        service.create(req("MoMo通道状态", "STATE", "REALTIME", "%", "etl/ug/momo_channel.sql"), PROJECT);

        org.mockito.ArgumentCaptor<MetricDef> captor =
                org.mockito.ArgumentCaptor.forClass(MetricDef.class);
        verify(writeService).insertWithMetadata(captor.capture(), any());
        assertThat(captor.getValue().getUnit()).isEmpty();
        assertThat(captor.getValue().getAggType()).isEqualTo(MetricAggType.LAST);
    }

    @Test
    @DisplayName("新增：必填项缺失时报 400，且说明是哪个字段")
    void createRejectsBlankRequiredFields() {
        assertThatThrownBy(() -> service.create(
                req("  ", "NUMERIC", "DAILY", "%", "etl/ug/reg_success_rate.sql"), PROJECT))
                .isInstanceOf(BizException.class)
                .hasMessageContaining("指标名称不能为空");
        IndicatorSaveReq blankTable = new IndicatorSaveReq("注册成功率", "说明", "NUMERIC", "DAILY",
                PROJECT, "  ", "etl/ug/reg_success_rate.sql", "%", "运营", List.of());
        assertThatThrownBy(() -> service.create(blankTable, PROJECT))
                .isInstanceOf(BizException.class)
                .hasMessageContaining("宽表不能为空");
    }

    /* ---------------- 编辑 ---------------- */

    @Test
    @DisplayName("编辑：被规则引用时，改宽表/口径路径等取值语义字段一律 409")
    void updateRejectsSemanticChangeWhenReferenced() {
        when(indicatorRepository.findById(1L)).thenReturn(Optional.of(numericRow(1L, CODE)));
        when(indicatorRepository.findEnabledRuleIds(List.of(1L))).thenReturn(Map.of(1L, List.of(11L, 12L)));

        IndicatorSaveReq req = new IndicatorSaveReq("新客opt-in注册成功率", "说明", "NUMERIC", "DAILY",
                PROJECT, "another_view", "etl/ug/reg_success_rate.sql", "%", "运营", List.of());

        assertThatThrownBy(() -> service.update(1L, req, PROJECT))
                .isInstanceOf(BizException.class)
                .hasMessageContaining("不允许修改")
                .hasMessageContaining("宽表")
                .hasMessageContaining("11、12");
        verify(writeService, never()).updateWithMetadata(any(), any(), anyBoolean());
    }

    @Test
    @DisplayName("编辑：只改名称/负责团队等不影响取值的字段，即使被引用也放行")
    void updateAllowsMetadataOnlyChangeWhenReferenced() {
        when(indicatorRepository.findById(1L)).thenReturn(Optional.of(numericRow(1L, CODE)));
        when(indicatorRepository.findEnabledRuleIds(List.of(1L))).thenReturn(Map.of(1L, List.of(11L)));

        IndicatorSaveReq req = new IndicatorSaveReq("新客 opt-in 注册成功率(%)", "说明补一句", "NUMERIC",
                "DAILY", PROJECT, "mfs_lending_api_v101_vw", "etl/ug/reg_success_rate.sql", "%", "运营平台组", List.of());

        service.update(1L, req, PROJECT);

        verify(writeService).updateWithMetadata(any(), any(), anyBoolean());
    }

    @Test
    @DisplayName("编辑：允许换目录（文件名不变 → 编码不变），沿用原编码")
    void updateAllowsMovingScriptToAnotherDirectory() {
        when(indicatorRepository.findById(1L)).thenReturn(Optional.of(numericRow(1L, CODE)));
        IndicatorSaveReq req = new IndicatorSaveReq("注册成功率", "说明", "NUMERIC", "DAILY",
                PROJECT, "mfs_lending_api_v101_vw", "etl/ug_v2/" + CODE + ".sql", "%", "运营", List.of());

        service.update(1L, req, PROJECT);

        org.mockito.ArgumentCaptor<MetricDef> captor =
                org.mockito.ArgumentCaptor.forClass(MetricDef.class);
        org.mockito.ArgumentCaptor<Boolean> refresh = org.mockito.ArgumentCaptor.forClass(Boolean.class);
        verify(writeService).updateWithMetadata(captor.capture(), any(), refresh.capture());
        // 口径 SQL 路径变了但宽表没变 → 不重建自动血缘
        assertThat(refresh.getValue()).isFalse();
        assertThat(captor.getValue().getMetricCode()).isEqualTo(CODE);
        assertThat(captor.getValue().getSrcSqlPath()).isEqualTo("etl/ug_v2/" + CODE + ".sql");
        // sql_text 由大数据团队维护，编辑不得覆盖
        assertThat(captor.getValue().getSqlText()).isEqualTo("-- sql");
    }

    @Test
    @DisplayName("编辑：口径 SQL 路径指向另一个脚本时拒绝 —— 否则页面显示的脚本与真实取数脚本不一致，且无从发现")
    void updateRejectsPathPointingToAnotherScript() {
        when(indicatorRepository.findById(1L)).thenReturn(Optional.of(numericRow(1L, CODE)));
        IndicatorSaveReq req = new IndicatorSaveReq("注册成功率", "说明", "NUMERIC", "DAILY",
                PROJECT, "mfs_lending_api_v101_vw", "etl/ug/renamed_script.sql", "%", "运营", List.of());

        assertThatThrownBy(() -> service.update(1L, req, PROJECT))
                .isInstanceOf(BizException.class)
                .hasMessageContaining("指向了另一个脚本")
                .hasMessageContaining("renamed_script")
                .hasMessageContaining(CODE);

        verify(writeService, never()).updateWithMetadata(any(), any(), anyBoolean());
    }

    @Test
    @DisplayName("编辑：口径 SQL 路径推不出编码时拒绝（与新增同规则，不做兜底）")
    void updateRejectsUndeivableMetricCode() {
        when(indicatorRepository.findById(1L)).thenReturn(Optional.of(numericRow(1L, CODE)));
        IndicatorSaveReq req = new IndicatorSaveReq("注册成功率", "说明", "NUMERIC", "DAILY",
                PROJECT, "mfs_lending_api_v101_vw", "etl/ug/", "%", "运营", List.of());

        assertThatThrownBy(() -> service.update(1L, req, PROJECT))
                .isInstanceOf(BizException.class)
                .hasMessageContaining("无法从「口径 SQL 路径」推导指标编码");

        verify(writeService, never()).updateWithMetadata(any(), any(), anyBoolean());
    }

    /* ---------------- 删除 ---------------- */

    @Test
    @DisplayName("删除：被启用规则引用时拒绝，并给出规则 ID")
    void deleteRejectsWhenReferenced() {
        when(indicatorRepository.findById(1L)).thenReturn(Optional.of(numericRow(1L, CODE)));
        when(indicatorRepository.findEnabledRuleIds(List.of(1L))).thenReturn(Map.of(1L, List.of(31L)));

        assertThatThrownBy(() -> service.delete(1L, PROJECT))
                .isInstanceOf(BizException.class)
                .hasMessageContaining("被 1 条启用规则引用")
                .hasMessageContaining("31")
                .hasMessageContaining("取不到值");
        verify(writeService, never()).deleteWithMetadata(anyLong());
    }

    @Test
    @DisplayName("删除：无引用时连标签与血缘一起清掉")
    void deleteRemovesOwnMetadata() {
        when(indicatorRepository.findById(1L)).thenReturn(Optional.of(numericRow(1L, CODE)));

        service.delete(1L, PROJECT);

        verify(writeService).deleteWithMetadata(1L);
    }

    /* ---------------- 自检 ---------------- */

    @Test
    @DisplayName("自检：草稿不参与评估，ok=false 且说明未检查数据链路")
    void checkDraftFails() {
        MetricDef draft = numericRow(1L, CODE);
        draft.setVisibility(IndicatorVisibility.DRAFT);
        draft.setStatus(IndicatorStatus.PAUSED);
        when(indicatorRepository.findById(1L)).thenReturn(Optional.of(draft));

        IndicatorCheckRsp result = service.check(1L, PROJECT, "zhangsan");

        assertThat(result.ok()).isFalse();
        assertThat(result.source()).isEqualTo(CheckSource.LOCAL_CHAIN);
        assertThat(result.note()).contains("草稿").contains("未请求远端 Magic API");
        verify(indicatorRepository).insertCheckLog(eq(1L), eq(PROJECT), eq(CheckSource.LOCAL_CHAIN),
                eq(false), any(), anyLong(), eq("zhangsan"));
    }

    @Test
    @DisplayName("自检：权威层没有数据时 ok=false，并提示「缺数不等于 0」")
    void checkMissingDataFails() {
        when(indicatorRepository.findById(1L)).thenReturn(Optional.of(numericRow(1L, CODE)));
        when(metricFactRepository.findLatestValues(PROJECT)).thenReturn(Map.of());

        IndicatorCheckRsp result = service.check(1L, PROJECT, null);

        assertThat(result.ok()).isFalse();
        assertThat(result.note()).contains("没有任何该指标的数据").contains("缺数不等于值为 0");
    }

    @Test
    @DisplayName("自检：数据超过该粒度的 stale-after 时 ok=false，并解释为什么不能拿旧值比阈值")
    void checkStaleDataFails() {
        when(indicatorRepository.findById(1L)).thenReturn(Optional.of(numericRow(1L, CODE)));
        when(metricFactRepository.findLatestValues(PROJECT))
                .thenReturn(Map.of(CODE, latest(new BigDecimal("98.5"), null, Duration.ofHours(30))));

        IndicatorCheckRsp result = service.check(1L, PROJECT, null);

        assertThat(result.ok()).isFalse();
        assertThat(result.note()).contains("数据已过期").contains("新鲜度阈值").contains("静默");
    }

    @Test
    @DisplayName("自检：新鲜度用 stat_time_utc 判定 —— 缺 UTC 列时不能猜，直接判不通过")
    void checkWithoutUtcColumnFails() {
        when(indicatorRepository.findById(1L)).thenReturn(Optional.of(numericRow(1L, CODE)));
        MetricLatestValue noUtc = new MetricLatestValue(CODE, BIZ_DATE, LocalDateTime.of(2026, 9, 21, 8, 0),
                null, new BigDecimal("98.5"), null);
        when(metricFactRepository.findLatestValues(PROJECT)).thenReturn(Map.of(CODE, noUtc));

        IndicatorCheckRsp result = service.check(1L, PROJECT, null);

        assertThat(result.ok()).isFalse();
        assertThat(result.note()).contains("stat_time_utc");
    }

    @Test
    @DisplayName("自检：数据新鲜且字典已发布时 ok=true，并写明只查了本地权威层")
    void checkFreshDataPasses() {
        when(indicatorRepository.findById(1L)).thenReturn(Optional.of(numericRow(1L, CODE)));
        when(metricFactRepository.findLatestValues(PROJECT))
                .thenReturn(Map.of(CODE, latest(new BigDecimal("98.5"), null, Duration.ofHours(2))));

        IndicatorCheckRsp result = service.check(1L, PROJECT, "zhangsan");

        assertThat(result.ok()).isTrue();
        assertThat(result.note()).contains("本地权威层就绪").contains("未请求远端 Magic API");
        verify(indicatorRepository).insertCheckLog(eq(1L), eq(PROJECT), eq(CheckSource.LOCAL_CHAIN),
                eq(true), any(), anyLong(), eq("zhangsan"));
    }

    @Test
    @DisplayName("自检：距今时长按「N 小时 M 分」排版，数字与单位之间有空格")
    void checkHumanizesAgeWithSpaces() {
        when(indicatorRepository.findById(1L)).thenReturn(Optional.of(numericRow(1L, CODE)));
        when(metricFactRepository.findLatestValues(PROJECT))
                .thenReturn(Map.of(CODE, latest(new BigDecimal("98.5"), null, Duration.ofMinutes(165))));

        IndicatorCheckRsp result = service.check(1L, PROJECT, null);

        assertThat(result.note()).containsPattern("距今 \\d+ 小时 \\d+ 分");
    }

    @Test
    @DisplayName("自检：最近一次自检结论会进详情")
    void detailUsesLatestCheckLog() {
        when(indicatorRepository.findById(1L)).thenReturn(Optional.of(numericRow(1L, CODE)));
        MetricCheckLog checkLog = new MetricCheckLog();
        checkLog.setOk(true);
        checkLog.setNote("本地权威层就绪");
        checkLog.setSource(CheckSource.LOCAL_CHAIN);
        checkLog.setCheckedAt(LocalDateTime.of(2026, 9, 22, 10, 0));
        when(indicatorRepository.findLatestCheck(1L)).thenReturn(Optional.of(checkLog));

        IndicatorDetailRsp detail = service.detail(1L, PROJECT);

        assertThat(detail.lastCheck().ok()).isTrue();
        assertThat(detail.lastCheck().note()).isEqualTo("本地权威层就绪");
    }

    /* ---------------- 夹具 ---------------- */

    private static MetricDef numericRow(long id, String code) {
        MetricDef row = baseRow(id, code);
        row.setMetricName("新客opt-in注册成功率");
        row.setMetricDesc("口径：注册成功数 / 发起注册数");
        row.setIndicatorKind(IndicatorKind.NUMERIC);
        row.setValueType(MetricValueType.NUMBER);
        row.setAggType(MetricAggType.RATIO);
        row.setUnit("%");
        row.setScale(2);
        row.setNumeratorDesc("注册成功数");
        row.setDenominatorDesc("发起注册数");
        row.setSrcTable("mfs_lending_api_v101_vw");
        row.setOwnerCode("运营");
        return row;
    }

    /** SUM 型（交易总额这类流量指标），用于验证逐日相加。 */
    private static MetricDef sumRow(long id, String code) {
        MetricDef row = baseRow(id, code);
        row.setMetricName("交易总额");
        row.setMetricDesc("每日交易总金额(元)");
        row.setIndicatorKind(IndicatorKind.STATISTICAL);
        row.setValueType(MetricValueType.NUMBER);
        row.setAggType(MetricAggType.SUM);
        row.setUnit("元");
        row.setScale(0);
        row.setSrcTable("transaction_summary_vw");
        row.setOwnerCode("运营");
        return row;
    }

    private static MetricDef stateRow(long id, String code, Grain grain) {
        MetricDef row = baseRow(id, code, grain);
        row.setMetricName("MoMo通道状态");
        row.setMetricDesc("状态: NORMAL / DEGRADED / DOWN");
        row.setIndicatorKind(IndicatorKind.STATE);
        row.setValueType(MetricValueType.STATE);
        row.setAggType(MetricAggType.LAST);
        row.setUnit("");
        row.setScale(4);
        row.setSrcTable("momo_channel_vw");
        row.setOwnerCode("运维");
        return row;
    }

    /** 三个夹具的公共部分：只放「三条指标都一样」的字段，差异留给各自补齐。 */
    private static MetricDef baseRow(long id, String code) {
        return baseRow(id, code, Grain.DAILY);
    }

    private static MetricDef baseRow(long id, String code, Grain grain) {
        MetricDef row = new MetricDef();
        row.setId(id);
        row.setProjectCode(PROJECT);
        row.setMetricCode(code);
        row.setGrain(grain);
        row.setFreqText(IndicatorRules.freqTextOf(grain));
        row.setSrcSqlPath("etl/ug/" + code + ".sql");
        row.setSqlText("-- sql");
        row.setVisibility(IndicatorVisibility.PUBLISHED);
        row.setStatus(IndicatorStatus.ONLINE);
        row.setUpdatedAt(LocalDateTime.of(2026, 9, 21, 9, 30));
        return row;
    }

    private static MetricLatestValue latest(BigDecimal valueNum, String valueCode, Duration age) {
        LocalDateTime utc = LocalDateTime.ofInstant(Instant.now().minus(age), ZoneOffset.UTC);
        return new MetricLatestValue(CODE, BIZ_DATE, utc, utc, valueNum, valueCode);
    }

    private static IndicatorSaveReq req(String name, String type, String granularity, String unit, String sql) {
        return new IndicatorSaveReq(name, "口径说明", type, granularity, PROJECT,
                "mfs_lending_api_v101_vw", sql, unit, "运营", List.of("漏斗"));
    }
}

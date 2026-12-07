package com.md.dataplatform.server.repository;

import com.md.dataplatform.model.metric.CheckSource;
import com.md.dataplatform.model.metric.Grain;
import com.md.dataplatform.model.metric.IndicatorKind;
import com.md.dataplatform.model.metric.IndicatorStatus;
import com.md.dataplatform.model.metric.IndicatorVisibility;
import com.md.dataplatform.model.metric.LineageDirection;
import com.md.dataplatform.model.metric.MetricAggType;
import com.md.dataplatform.model.metric.MetricCheckLog;
import com.md.dataplatform.model.metric.MetricDayCoverage;
import com.md.dataplatform.model.metric.MetricDef;
import com.md.dataplatform.model.metric.MetricFactRow;
import com.md.dataplatform.model.metric.MetricLineage;
import com.md.dataplatform.model.metric.MetricSyncCursor;
import com.md.dataplatform.model.metric.MetricValueType;
import com.md.dataplatform.model.metric.SyncTarget;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.mybatis.spring.annotation.MapperScan;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.SpringBootConfiguration;
import org.springframework.boot.autoconfigure.EnableAutoConfiguration;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.ComponentScan;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * 数据层真库验收（<b>opt-in，默认不跑</b>）。
 *
 * <p>为什么必须有这个文件：{@code md-data-server} 其余单测全是把 repository mock 掉的，
 * 它们只能证明「service 调用了哪个方法」，证明不了「MyBatis 真发出去的 SQL 长什么样、列映射到哪个字段」。
 * 而这一层最容易出的错恰恰是后者：映射对不上时 MyBatis 不报错，只是把字段留成 null / 默认值，
 * 页面看起来正常、数字却是错的（{@code is_ready} 读成 false 就是「告警静默停摆」）。
 *
 * <p>名字以 {@code IT} 结尾：surefire 默认不会跑到它，正常构建不受影响。运行方式：
 * <pre>
 *   MD_DATA_IT=true mvn -o test -Dtest=RepositoryIT -pl md-data-server
 * </pre>
 * 需要目标库里已经执行过 {@code docs/data/db/md_data.sql}。连接串取自 MYSQL_HOST / MYSQL_PORT /
 * MD_DATA_DB / MYSQL_USERNAME / MYSQL_PASSWORD，默认值与 {@code application.yml} 一致
 * （与 agent-platform 同一台 MySQL）。
 *
 * <p><b>方言前提</b>：三个 upsert（metric_fact / metric_sync_cursor / metric_day_coverage）
 * 用的是 MySQL ≥ 8.0.19 的行别名 {@code AS new} —— 生产库与这台共享开发库（MySQL 8.0.20）都满足。
 * 若换成本地 MariaDB（实测 11.4.4）会直接报 1064，需要把这三处临时换成
 * {@code ON DUPLICATE KEY UPDATE col = VALUES(col)} 再跑，跑完换回来 ——
 * 换的只是 UPDATE 子句里「值从哪来」，列清单与参数绑定完全一致。
 */
@EnabledIfEnvironmentVariable(named = "MD_DATA_IT", matches = "true")
@SpringBootTest(classes = RepositoryIT.ItApp.class,
        webEnvironment = SpringBootTest.WebEnvironment.NONE,
        properties = {
                "mybatis-plus.configuration.map-underscore-to-camel-case=true",
                "mybatis-plus.configuration.default-enum-type-handler="
                        + "com.baomidou.mybatisplus.core.handlers.MybatisEnumTypeHandler",
                "spring.main.banner-mode=off"
        })
class RepositoryIT {

    /**
     * 连接串与 {@code application.yml} 同源同默认值。
     *
     * <p>不把 URL 抄死在这里：抄一份就会出现「改了配置忘了改测试」—— 验收跑在一个和线上不同的库上，
     * 全绿也没有意义。真库验收的价值全在于它打的是那个库。
     */
    @DynamicPropertySource
    static void datasourceProperties(DynamicPropertyRegistry registry) {
        registry.add("spring.datasource.url", RepositoryIT::jdbcUrl);
        registry.add("spring.datasource.username", () -> env("MYSQL_USERNAME", "root"));
        registry.add("spring.datasource.password", () -> env("MYSQL_PASSWORD", ""));
        registry.add("spring.datasource.driver-class-name", () -> "com.mysql.cj.jdbc.Driver");
    }

    private static String jdbcUrl() {
        String host = env("MYSQL_HOST", "106.53.145.158");
        String port = env("MYSQL_PORT", "30306");
        String database = env("MD_DATA_DB", "md-data-platform");
        return "jdbc:mysql://" + host + ":" + port + "/" + database
                + "?useUnicode=true&characterEncoding=utf-8&useSSL=false"
                + "&allowPublicKeyRetrieval=true&serverTimezone=Asia/Shanghai";
    }

    private static String env(String key, String fallback) {
        String value = System.getenv(key);
        return value == null || value.isBlank() ? fallback : value;
    }

    private static final String PROJECT = "IT-Uganda";
    private static final String CODE = "it_reg_success_rate";
    private static final LocalDate BIZ_DATE = LocalDate.of(2026, 1, 5);

    /** 最小 Spring 上下文：只装数据源 + MyBatis-Plus + mapper，不引 web / 安全 / Nacos。 */
    @SpringBootConfiguration
    @EnableAutoConfiguration
    @MapperScan("com.md.dataplatform.server.mapper")
    @ComponentScan("com.md.dataplatform.server.repository")
    static class ItApp {
    }

    @Autowired
    private IndicatorRepository indicatorRepository;
    @Autowired
    private MetricDictRepository dictRepository;
    @Autowired
    private MetricSyncCursorRepository cursorRepository;
    @Autowired
    private MetricDayCoverageRepository coverageRepository;
    @Autowired
    private MetricFactRepository factRepository;
    @Autowired
    private JdbcTemplate jdbcTemplate;

    /*
     * 前后各清一次，缺一不可。
     *
     * 只写 @BeforeEach 看着更"省"，但最后一个用例的数据会留在库里 —— 本地起的一次性
     * MariaDB 上无所谓，而这个验收现在打的是**共享开发库**：留下的 IT-Uganda 指标与血缘
     * 会一直躺在那儿，被别人的对账查询看见。清理成本是几条 DELETE，不值得省。
     */
    @BeforeEach
    @AfterEach
    void cleanUp() {
        jdbcTemplate.update("DELETE FROM metric_fact WHERE project_code = ?", PROJECT);
        jdbcTemplate.update("DELETE FROM metric_day_coverage WHERE project_code = ?", PROJECT);
        jdbcTemplate.update("DELETE FROM metric_sync_cursor WHERE project_code = ?", PROJECT);
        jdbcTemplate.update("DELETE FROM alert_rule WHERE project_code = ?", PROJECT);
        List<Long> ids = jdbcTemplate.queryForList(
                "SELECT id FROM metric_def WHERE project_code = ?", Long.class, PROJECT);
        for (Long id : ids) {
            indicatorRepository.deleteOwnMetadata(id);
            indicatorRepository.deleteById(id);
        }
    }

    /* ---------------- metric_def：CRUD 与「不许写」的列 ---------------- */

    @Test
    @DisplayName("metric_def 增删改查：枚举/主键回填/裸列全对上")
    void metricDefCrudRoundTrip() {
        long id = indicatorRepository.insert(newDef());
        assertThat(id).isPositive();

        MetricDef loaded = indicatorRepository.findById(id).orElseThrow();
        assertThat(loaded.getMetricCode()).isEqualTo(CODE);
        assertThat(loaded.getIndicatorKind()).isEqualTo(IndicatorKind.NUMERIC);
        assertThat(loaded.getValueType()).isEqualTo(MetricValueType.NUMBER);
        assertThat(loaded.getAggType()).isEqualTo(MetricAggType.RATIO);
        assertThat(loaded.getGrain()).isEqualTo(Grain.DAILY);
        assertThat(loaded.getVisibility()).isEqualTo(IndicatorVisibility.DRAFT);
        assertThat(loaded.getStatus()).isEqualTo(IndicatorStatus.PAUSED);
        assertThat(indicatorRepository.existsMetricCode(PROJECT, CODE)).isTrue();
        assertThat(indicatorRepository.findByProject(PROJECT)).hasSize(1);

        assertThat(indicatorRepository.deleteById(id)).isEqualTo(1);
        assertThat(indicatorRepository.findById(id)).isEmpty();
    }

    @Test
    @DisplayName("编辑写不到契约列与审计列：sql_text / metric_code / project_code / domain_code / updated_at 各归其位")
    void updateNeverTouchesContractAndAuditColumns() throws InterruptedException {
        long id = indicatorRepository.insert(newDef());
        // 模拟大数据团队按 src_sql_path 回填真 SQL、业务方定了领域
        jdbcTemplate.update("UPDATE metric_def SET sql_text = ?, domain_code = ? WHERE id = ?",
                "-- 真口径，由大数据团队维护", "funnel", id);
        LocalDateTime beforeUpdate = jdbcTemplate.queryForObject(
                "SELECT updated_at FROM metric_def WHERE id = ?", LocalDateTime.class, id);

        // DATETIME 只到秒，不睡够 1 秒看不出自动推进
        Thread.sleep(1100);

        MetricDef edit = indicatorRepository.findById(id).orElseThrow();
        edit.setMetricName("改过的名字");
        // 这几个字段在实体上标了 FieldStrategy.NEVER（或只读），就算被赋值也不该出现在 SQL 里
        edit.setSqlText("-- 平台瞎写的 SQL");
        edit.setMetricCode("renamed_by_platform");
        edit.setProjectCode("IT-Ghana");
        edit.setDomainCode("payment");
        edit.setUpdatedAt(LocalDateTime.of(2000, 1, 1, 0, 0));
        assertThat(indicatorRepository.update(edit)).isEqualTo(1);

        Map<String, Object> row = jdbcTemplate.queryForMap(
                "SELECT metric_name, sql_text, metric_code, project_code, domain_code, updated_at "
                        + "FROM metric_def WHERE id = ?", id);
        assertThat(row.get("metric_name")).isEqualTo("改过的名字");
        assertThat(row.get("sql_text")).isEqualTo("-- 真口径，由大数据团队维护");
        assertThat(row.get("metric_code")).isEqualTo(CODE);
        assertThat(row.get("project_code")).isEqualTo(PROJECT);
        assertThat(row.get("domain_code")).isEqualTo("funnel");
        // updated_at 必须由库的 ON UPDATE 自动推进，不能被实体里那个假时间写回去
        LocalDateTime afterUpdate = (LocalDateTime) row.get("updated_at");
        assertThat(afterUpdate).isAfter(beforeUpdate);
        assertThat(afterUpdate.getYear()).isNotEqualTo(2000);
    }

    /* ---------------- 标签 / 血缘 / 自检日志 ---------------- */

    @Test
    @DisplayName("标签：批量写、按指标分组读、清空")
    void tagsRoundTrip() {
        long id = indicatorRepository.insert(newDef());
        long other = indicatorRepository.insert(newDef("it_other"));

        indicatorRepository.replaceTags(id, List.of("漏斗", "核心"));
        indicatorRepository.replaceTags(other, List.of("数据"));

        assertThat(indicatorRepository.findTags(id)).containsExactlyInAnyOrder("漏斗", "核心");
        Map<Long, List<String>> grouped = indicatorRepository.findTagsByMetricIds(List.of(id, other));
        assertThat(grouped.get(id)).containsExactlyInAnyOrder("漏斗", "核心");
        assertThat(grouped.get(other)).containsExactly("数据");

        indicatorRepository.replaceTags(id, List.of());
        assertThat(indicatorRepository.findTags(id)).isEmpty();
    }

    @Test
    @DisplayName("血缘：自动那行可重建，人工登记的 ODS 节点不被连带删掉")
    void autoLineageReplacementKeepsManualNodes() {
        long id = indicatorRepository.insert(newDef());
        indicatorRepository.replaceAutoLineage(id, "mfs_lending_api_v101_vw");
        jdbcTemplate.update("INSERT INTO metric_lineage (metric_id, direction, node, node_type, sort_no)"
                + " VALUES (?, 'UPSTREAM', 'ods_lending_apply', 'ODS', 2)", id);

        indicatorRepository.replaceAutoLineage(id, "mfs_lending_api_v102_vw");

        List<MetricLineage> rows = indicatorRepository.findLineage(id);
        assertThat(rows).extracting(MetricLineage::getNode)
                .containsExactlyInAnyOrder("mfs_lending_api_v102_vw", "ods_lending_apply");
        assertThat(rows).extracting(MetricLineage::getDirection)
                .containsOnly(LineageDirection.UPSTREAM);
    }

    @Test
    @DisplayName("自检日志：一次一行，取最新一行，source 枚举往返")
    void checkLogRoundTrip() {
        long id = indicatorRepository.insert(newDef());

        indicatorRepository.insertCheckLog(id, PROJECT, CheckSource.LOCAL_CHAIN, true, "就绪", 12L, "zhangsan");
        indicatorRepository.insertCheckLog(id, PROJECT, CheckSource.LOCAL_CHAIN, false, "缺数", 34L, null);

        MetricCheckLog latest = indicatorRepository.findLatestCheck(id).orElseThrow();
        assertThat(latest.getOk()).isFalse();
        assertThat(latest.getNote()).isEqualTo("缺数");
        assertThat(latest.getSource()).isEqualTo(CheckSource.LOCAL_CHAIN);
        assertThat(latest.getCostMs()).isEqualTo(34);
        assertThat(latest.getCheckedBy()).isNull();
        // checked_at 由库默认值填，必须真的读回来（映射漏了就是 null）
        assertThat(latest.getCheckedAt()).isNotNull();
    }

    @Test
    @DisplayName("关联告警：只算启用中的规则，停用规则不算引用")
    void ruleRefsCountOnlyEnabledRules() {
        long id = indicatorRepository.insert(newDef());
        long enabled = insertRule("启用规则", 1);
        long disabled = insertRule("停用规则", 0);
        jdbcTemplate.update("INSERT INTO alert_rule_condition (rule_id, metric_id, sort_no) VALUES (?, ?, 1)",
                enabled, id);
        jdbcTemplate.update("INSERT INTO alert_rule_condition (rule_id, metric_id, sort_no) VALUES (?, ?, 1)",
                disabled, id);

        Map<Long, List<Long>> refs = indicatorRepository.findEnabledRuleIds(List.of(id));
        assertThat(refs.get(id)).containsExactly(enabled);
    }

    /* ---------------- 字典：同步链路读的那几列 ---------------- */

    @Test
    @DisplayName("字典查询：值形态/聚合语义按枚举读回，领域列读得到")
    void dictLoadMapsEnumsAndDomain() {
        long id = indicatorRepository.insert(newDef());
        jdbcTemplate.update("UPDATE metric_def SET domain_code = ? WHERE id = ?", "funnel", id);

        Map<String, MetricDef> dict = dictRepository.loadByProject(PROJECT);

        MetricDef def = dict.get(CODE);
        assertThat(def).isNotNull();
        assertThat(def.getValueType()).isEqualTo(MetricValueType.NUMBER);
        assertThat(def.getAggType()).isEqualTo(MetricAggType.RATIO);
        assertThat(def.getDomainCode()).isEqualTo("funnel");
        assertThat(def.getScale()).isEqualTo(2);
    }

    /* ---------------- 游标 / 到齐状态 ---------------- */

    @Test
    @DisplayName("同步游标：target_code 存的是 MYSQL/ES，读回来是 SyncTarget 枚举")
    void syncCursorRoundTripsTargetCode() {
        MetricSyncCursor cursor = cursorRepository.findOrInit(PROJECT, Grain.DAILY, SyncTarget.DORIS_TO_MYSQL);
        cursor.markSuccess(LocalDateTime.of(2026, 1, 5, 3, 0), 120, LocalDateTime.of(2026, 1, 5, 3, 1));
        cursorRepository.save(cursor);

        MetricSyncCursor loaded = cursorRepository.find(PROJECT, Grain.DAILY, SyncTarget.DORIS_TO_MYSQL)
                .orElseThrow();
        assertThat(loaded.getTarget()).isEqualTo(SyncTarget.DORIS_TO_MYSQL);
        assertThat(loaded.getGrain()).isEqualTo(Grain.DAILY);
        assertThat(loaded.getLastStatus()).isEqualTo("SUCCESS");
        assertThat(loaded.getLastRowCount()).isEqualTo(120);
        assertThat(loaded.getCursorTime()).isEqualTo(LocalDateTime.of(2026, 1, 5, 3, 0));
        // 另一条链路的游标必须互不干扰
        assertThat(cursorRepository.find(PROJECT, Grain.DAILY, SyncTarget.MYSQL_TO_ES)).isEmpty();
        assertThat(cursorRepository.findAll()).extracting(MetricSyncCursor::getProjectCode).contains(PROJECT);

        assertThat(jdbcTemplate.queryForObject(
                "SELECT target_code FROM metric_sync_cursor WHERE project_code = ?", String.class, PROJECT))
                .isEqualTo("MYSQL");
    }

    @Test
    @DisplayName("到齐状态：is_ready 读得回来（映射写错时它会永远是 false，告警就静默停摆）")
    void dayCoverageRoundTripsReadyFlag() {
        MetricDayCoverage ready = new MetricDayCoverage();
        ready.setProjectCode(PROJECT);
        ready.setGrain(Grain.DAILY);
        ready.setStatDate(BIZ_DATE);
        ready.setExpectedCnt(10);
        ready.setLoadedCnt(10);
        ready.setLocalCnt(10);
        ready.setLocalDimRows(24);
        ready.setUpstreamStatus("SUCCESS");
        ready.setMaxEtlTime(LocalDateTime.of(2026, 1, 5, 2, 0));
        ready.recompute();
        coverageRepository.save(ready);

        MetricDayCoverage loaded = coverageRepository.find(PROJECT, Grain.DAILY, BIZ_DATE).orElseThrow();
        assertThat(loaded.isReady()).isTrue();
        assertThat(loaded.getNotReadyReason()).isNull();
        assertThat(loaded.getLocalCnt()).isEqualTo(10);
        assertThat(loaded.getCheckedAt()).isNotNull();

        MetricDayCoverage shortDay = new MetricDayCoverage();
        shortDay.setProjectCode(PROJECT);
        shortDay.setGrain(Grain.DAILY);
        shortDay.setStatDate(BIZ_DATE.plusDays(1));
        shortDay.setExpectedCnt(10);
        shortDay.setLocalCnt(8);
        shortDay.setLocalDimRows(16);
        shortDay.setUpstreamStatus("SUCCESS");
        shortDay.recompute();
        coverageRepository.save(shortDay);

        List<MetricDayCoverage> range = coverageRepository.findRange(
                PROJECT, Grain.DAILY, BIZ_DATE, BIZ_DATE.plusDays(1));
        assertThat(range).hasSize(2);
        assertThat(range.get(0).isReady()).isTrue();
        assertThat(range.get(1).isReady()).isFalse();
        assertThat(range.get(1).getNotReadyReason()).isEqualTo(MetricDayCoverage.REASON_COUNT_SHORT);
    }

    /* ---------------- 事实表：写、幂等、各种读形态 ---------------- */

    @Test
    @DisplayName("事实表：upsert 幂等（不新增行、保留 created_at、刷新值），聚合与序列读得回来")
    void factUpsertAndReads() {
        List<MetricFactRow> first = List.of(
                factRow(LocalDateTime.of(2026, 1, 5, 1, 0), new BigDecimal("98.5")),
                factRow(LocalDateTime.of(2026, 1, 5, 2, 0), new BigDecimal("97.0")));
        assertThat(factRepository.upsertBatch(first)).isEqualTo(2);

        LocalDateTime createdAt = firstFactRowCreatedAt();
        assertThat(factRepository.findByDay(PROJECT, Grain.DAILY, BIZ_DATE)).hasSize(2);

        // 同一业务键再来一次（值变了）：行数不变、值刷新、created_at 不动
        assertThat(factRepository.upsertBatch(List.of(
                factRow(LocalDateTime.of(2026, 1, 5, 1, 0), new BigDecimal("99.9"))))).isEqualTo(1);
        assertThat(factRepository.findByDay(PROJECT, Grain.DAILY, BIZ_DATE)).hasSize(2);
        // 同一业务键被覆盖，但 created_at 必须保留首次入库的时刻
        assertThat(firstFactRowCreatedAt()).isEqualTo(createdAt);

        Map<String, MetricLatestValue> latest = factRepository.findLatestValues(PROJECT);
        assertThat(latest).containsOnlyKeys(CODE);
        assertThat(latest.get(CODE).valueNum()).isEqualByComparingTo("97.0");
        assertThat(latest.get(CODE).statTime()).isEqualTo(LocalDateTime.of(2026, 1, 5, 2, 0));
        assertThat(latest.get(CODE).statTimeUtc()).isNotNull();

        List<DayAggregate> aggregates = factRepository.aggregateByDay(
                PROJECT, Grain.DAILY, BIZ_DATE, BIZ_DATE);
        assertThat(aggregates).hasSize(1);
        assertThat(aggregates.get(0).localCnt()).isEqualTo(1);
        assertThat(aggregates.get(0).localDimRows()).isEqualTo(2);
        assertThat(aggregates.get(0).maxEtlTime()).isNotNull();

        assertThat(factRepository.findMaxStatDate(PROJECT, CODE)).contains(BIZ_DATE);
        assertThat(factRepository.findSeriesRows(PROJECT, CODE, BIZ_DATE, BIZ_DATE)).hasSize(2);
        assertThat(factRepository.findChangedSince(PROJECT, Grain.DAILY, null, 10)).hasSize(2);

        // 整日重建：删掉整天再插，只留新给的行
        assertThat(factRepository.replaceDay(PROJECT, Grain.DAILY,
                BIZ_DATE, List.of(factRow(LocalDateTime.of(2026, 1, 5, 3, 0), new BigDecimal("95.0")))))
                .isEqualTo(1);
        assertThat(factRepository.findByDay(PROJECT, Grain.DAILY, BIZ_DATE)).hasSize(1);
    }

    /* ---------------- 夹具 ---------------- */

    private static MetricDef newDef() {
        return newDef(CODE);
    }

    private static MetricDef newDef(String code) {
        MetricDef row = new MetricDef();
        row.setProjectCode(PROJECT);
        row.setMetricCode(code);
        row.setMetricName("IT 注册成功率");
        row.setMetricDesc("口径：注册成功数 / 发起注册数");
        row.setIndicatorKind(IndicatorKind.NUMERIC);
        row.setValueType(MetricValueType.NUMBER);
        row.setAggType(MetricAggType.RATIO);
        row.setGrain(Grain.DAILY);
        row.setFreqText("每日08:00");
        row.setUnit("%");
        row.setScale(2);
        row.setSrcTable("mfs_lending_api_v101_vw");
        row.setSrcSqlPath("etl/ug/" + code + ".sql");
        // 平台新建指标时由 service 显式写这两个值（DDL 默认是 PUBLISHED/ONLINE）；
        // 夹具写非默认值，读回来才能证明枚举映射真的生效。
        row.setVisibility(IndicatorVisibility.DRAFT);
        row.setStatus(IndicatorStatus.PAUSED);
        return row;
    }

    private static MetricFactRow factRow(LocalDateTime statTime, BigDecimal valueNum) {
        MetricFactRow row = new MetricFactRow();
        row.setStatDate(BIZ_DATE);
        row.setProjectCode(PROJECT);
        row.setMetricCode(CODE);
        row.setGrain(Grain.DAILY);
        row.setStatTime(statTime);
        row.setDimChannel("ALL");
        row.setDimCustomerSegment("ALL");
        row.setValueNum(valueNum);
        row.setNumerator(new BigDecimal("985"));
        row.setDenominator(new BigDecimal("1000"));
        row.setEtlBatchId("it-batch-1");
        row.setCalcVersion("v1");
        row.setEtlTime(statTime.plusMinutes(5));
        row.setStatTimeUtc(statTime.minusHours(3));
        row.setEtlTimeUtc(statTime.plusMinutes(5).minusHours(3));
        row.setProjectTz("Africa/Kampala");
        row.setMetricName("IT 注册成功率");
        row.setValueType(MetricValueType.NUMBER.name());
        row.setAggType(MetricAggType.RATIO.name());
        row.setUnit("%");
        row.setScale(2);
        return row;
    }

    private long insertRule(String name, int enabled) {
        jdbcTemplate.update("INSERT INTO alert_rule (project_code, rule_name, enabled) VALUES (?, ?, ?)",
                PROJECT, name, enabled);
        return jdbcTemplate.queryForObject(
                "SELECT id FROM alert_rule WHERE project_code = ? AND rule_name = ?", Long.class, PROJECT, name);
    }

    /** 该业务日第一条（id 最小）事实行的 created_at。 */
    private LocalDateTime firstFactRowCreatedAt() {
        return jdbcTemplate.queryForObject(
                "SELECT created_at FROM metric_fact WHERE project_code = ? AND stat_date = ?"
                        + " ORDER BY id LIMIT 1",
                LocalDateTime.class, PROJECT, BIZ_DATE);
    }
}

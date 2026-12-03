package com.md.dataplatform.server.controller;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.SerializationFeature;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.md.admin.common.core.exception.BizException;
import com.md.dataplatform.model.metric.CheckSource;
import com.md.dataplatform.model.metric.Grain;
import com.md.dataplatform.model.metric.IndicatorKind;
import com.md.dataplatform.model.metric.IndicatorStatus;
import com.md.dataplatform.model.metric.IndicatorVisibility;
import com.md.dataplatform.model.rsp.IndicatorCheckRsp;
import com.md.dataplatform.model.rsp.IndicatorDetailRsp;
import com.md.dataplatform.model.rsp.IndicatorLineageRsp;
import com.md.dataplatform.model.rsp.IndicatorPointRsp;
import com.md.dataplatform.model.rsp.IndicatorRsp;
import com.md.dataplatform.server.service.IndicatorService;
import com.md.dataplatform.server.web.DataPlatformExceptionHandler;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.springframework.http.converter.json.Jackson2ObjectMapperBuilder;
import org.springframework.http.converter.json.MappingJackson2HttpMessageConverter;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.time.LocalDateTime;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.TreeSet;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * <b>前后端契约测试</b>：把 md-data-hub 前端 api/indicators.ts + types.ts 里声明的字段名、
 * 路径、状态码、日期格式全部钉死。
 *
 * <p>为什么值得单独一个测试类：这些字段是跨仓库契约，改后端时前端不会编译报错，
 * 只会安静地渲染出一列「—」。用断言把「契约长什么样」写进代码，
 * 改名的人至少会在 CI 上看见自己破坏了什么。
 *
 * <p>用 standalone MockMvc（不起 Spring 容器）：不依赖数据库、不依赖安全配置，
 * 跑得快，也更纯粹地只验证 HTTP 层的行为。
 */
class IndicatorControllerContractTest {

    /** 前端 IndicatorSummary 的全部字段，一个不多一个不少。 */
    private static final Set<String> SUMMARY_KEYS = Set.of(
            "id", "name", "desc", "type", "granularity", "freq", "project", "table", "sql",
            "status", "baseValue", "unit", "owner", "tags", "visibility", "ruleCount", "updatedAt");

    /** 前端 IndicatorDetail 在 IndicatorSummary 之上追加的字段。 */
    private static final Set<String> DETAIL_EXTRA_KEYS =
            Set.of("series", "ruleIds", "sqlText", "lineage", "lastCheck");

    /** 与生产一致的 Jackson：注册 JavaTimeModule 并把时间写成 ISO 字符串。 */
    /**
     * 与生产一致的 Jackson 配置：注册 JavaTimeModule，并关掉 WRITE_DATES_AS_TIMESTAMPS。
     *
     * <p>关掉它对应 application.yml 里的 spring.jackson.serialization.write-dates-as-timestamps=false。
     * 不关的话 LocalDateTime 会序列化成 [2026,9,21,9,30]，前端 Date.parse 得到 NaN，
     * 所有时间列都显示成「—」——所以这一步是契约的一部分，不是测试环境的顺手配置。
     */
    private final ObjectMapper json = Jackson2ObjectMapperBuilder.json()
            .featuresToDisable(SerializationFeature.WRITE_DATES_AS_TIMESTAMPS)
            .build();
    private IndicatorService service;
    private MockMvc mockMvc;

    @BeforeEach
    void setUp() {
        service = mock(IndicatorService.class);
        mockMvc = MockMvcBuilders.standaloneSetup(new IndicatorController(service))
                .setControllerAdvice(new DataPlatformExceptionHandler())
                .setMessageConverters(new MappingJackson2HttpMessageConverter(json))
                .build();
    }

    @Test
    @DisplayName("列表返回裸 JSON 数组，字段与 IndicatorSummary 完全一致")
    void listMatchesSummaryContract() throws Exception {
        when(service.list("MTN-Uganda")).thenReturn(List.of(summaryRsp()));

        MvcResult result = mockMvc.perform(get("/api/indicators")
                        .param("project", "MTN-Uganda")
                        .header("X-Project", "MTN-Uganda"))
                .andExpect(status().isOk())
                .andReturn();

        JsonNode array = json.readTree(result.getResponse().getContentAsString(StandardCharsets.UTF_8));
        assertThat(array.isArray()).isTrue();
        assertThat(array.size()).isEqualTo(1);
        JsonNode item = array.get(0);
        assertThat(fieldNames(item)).isEqualTo(SUMMARY_KEYS);
        // 枚举必须以大写字面量出现：前端的 TYPE_TEXT[row.type] / GRANULARITY_TEXT[row.granularity] 靠它查表
        assertThat(item.get("type").asText()).isEqualTo("NUMERIC");
        assertThat(item.get("granularity").asText()).isEqualTo("DAILY");
        assertThat(item.get("status").asText()).isEqualTo("ONLINE");
        assertThat(item.get("visibility").asText()).isEqualTo("PUBLISHED");
        assertThat(item.get("tags").isArray()).isTrue();
        assertThat(item.get("ruleCount").asInt()).isEqualTo(2);
    }

    @Test
    @DisplayName("列表在 /data/indicators 前缀下同样可用（直连服务与运维脚本用）")
    void listAlsoServedUnderDataPrefix() throws Exception {
        when(service.list("MTN-Uganda")).thenReturn(List.of());

        mockMvc.perform(get("/data/indicators").header("X-Project", "MTN-Uganda"))
                .andExpect(status().isOk());
    }

    @Test
    @DisplayName("详情字段 = 列表字段 + 5 个详情专属字段，嵌套结构也对得上")
    void detailMatchesDetailContract() throws Exception {
        when(service.detail(eq(7L), any())).thenReturn(detailRsp());

        MvcResult result = mockMvc.perform(get("/api/indicators/7").header("X-Project", "MTN-Uganda"))
                .andExpect(status().isOk())
                .andReturn();

        JsonNode node = json.readTree(result.getResponse().getContentAsString(StandardCharsets.UTF_8));
        Set<String> expected = new LinkedHashSet<>(SUMMARY_KEYS);
        expected.addAll(DETAIL_EXTRA_KEYS);
        assertThat(fieldNames(node)).isEqualTo(expected);

        // 抽屉会直接渲染 lineage.upstream / lineage.downstream，两个 key 必须都在
        assertThat(fieldNames(node.get("lineage"))).isEqualTo(Set.of("upstream", "downstream"));
        // 抽屉直接读 lastCheck.ok / .at / .note
        assertThat(fieldNames(node.get("lastCheck")))
                .containsExactlyInAnyOrder("ok", "note", "source", "at");
        assertThat(fieldNames(node.get("series").get(0))).isEqualTo(Set.of("at", "value"));
        assertThat(node.get("ruleIds").get(0).asLong()).isEqualTo(11L);
    }

    @Test
    @DisplayName("时间字段是 ISO 字符串而不是数字数组 —— 前端用 Date.parse 解析")
    void timestampsAreIsoStrings() throws Exception {
        when(service.list("MTN-Uganda")).thenReturn(List.of(summaryRsp()));

        MvcResult result = mockMvc.perform(get("/api/indicators").header("X-Project", "MTN-Uganda"))
                .andExpect(status().isOk())
                .andReturn();

        JsonNode item = json.readTree(result.getResponse().getContentAsString(StandardCharsets.UTF_8)).get(0);
        assertThat(item.get("updatedAt").isTextual()).isTrue();
        assertThat(item.get("updatedAt").asText()).startsWith("2026-09-21T09:30");
    }

    @Test
    @DisplayName("删除返回非空 JSON 体：前端 deleteIndicator 一定会 response.json()")
    void deleteReturnsJsonBody() throws Exception {
        MvcResult result = mockMvc.perform(delete("/api/indicators/7").header("X-Project", "MTN-Uganda"))
                .andExpect(status().isOk())
                .andReturn();

        String body = result.getResponse().getContentAsString(StandardCharsets.UTF_8);
        assertThat(body).isNotBlank();
        assertThat(json.readTree(body).get("deleted").asBoolean()).isTrue();
    }

    @Test
    @DisplayName("自检返回 { ok, note }：抽屉用 note 直接弹消息")
    void checkReturnsOkAndNote() throws Exception {
        when(service.check(eq(7L), any(), any())).thenReturn(
                new IndicatorCheckRsp(true, "本地权威层就绪", CheckSource.LOCAL_CHAIN,
                        LocalDateTime.of(2026, 9, 22, 10, 0)));

        MvcResult result = mockMvc.perform(post("/api/indicators/7/check").header("X-Project", "MTN-Uganda"))
                .andExpect(status().isOk())
                .andReturn();

        JsonNode node = json.readTree(result.getResponse().getContentAsString(StandardCharsets.UTF_8));
        assertThat(node.get("ok").asBoolean()).isTrue();
        assertThat(node.get("note").asText()).isEqualTo("本地权威层就绪");
    }

    @Test
    @DisplayName("错误响应体用 message 字段 —— 前端 readApiError 只认 error/message")
    void errorBodyUsesMessageField() throws Exception {
        when(service.detail(eq(404L), any())).thenThrow(new BizException(404, "指标不存在：#404"));

        MvcResult result = mockMvc.perform(get("/api/indicators/404").header("X-Project", "MTN-Uganda"))
                .andExpect(status().isNotFound())
                .andReturn();

        JsonNode node = json.readTree(result.getResponse().getContentAsString(StandardCharsets.UTF_8));
        assertThat(node.get("message").asText()).isEqualTo("指标不存在：#404");
        assertThat(node.get("code").asInt()).isEqualTo(404);
        assertThat(node.get("path").asText()).isEqualTo("/api/indicators/404");
    }

    @Test
    @DisplayName("冲突（删除被引用 / 编辑口径）返回 409，前端会把它当成错误弹出来")
    void conflictIsNotSwallowedAsSuccess() throws Exception {
        doThrow(new BizException(409, "指标被 1 条启用规则引用，请先解除引用"))
                .when(service).delete(eq(7L), any());

        MvcResult result = mockMvc.perform(delete("/api/indicators/7").header("X-Project", "MTN-Uganda"))
                .andExpect(status().isConflict())
                .andReturn();

        // 关键点：不能是 200。200 会让前端把失败当成功，页面刷新后指标还在，用户以为编辑没生效。
        assertThat(json.readTree(result.getResponse().getContentAsString(StandardCharsets.UTF_8)).get("message").asText())
                .contains("请先解除引用");
    }

    @Test
    @DisplayName("两处站点不一致时直接拒绝，且错误里能看出是站点写串了")
    void mismatchedProjectIsRejected() throws Exception {
        MvcResult result = mockMvc.perform(get("/api/indicators")
                        .param("project", "MTN-Ghana")
                        .header("X-Project", "MTN-Uganda"))
                .andExpect(status().isBadRequest())
                .andReturn();

        assertThat(json.readTree(result.getResponse().getContentAsString(StandardCharsets.UTF_8))
                .get("message").asText()).contains("站点标识不一致");
    }

    @Test
    @DisplayName("站点缺失时返回 400（校验在服务层，控制器负责把 BizException 映射成状态码）")
    void missingProjectIsRejected() throws Exception {
        when(service.list(null)).thenThrow(new BizException(400, "缺少站点标识：请带 X-Project 请求头"));

        MvcResult result = mockMvc.perform(get("/api/indicators"))
                .andExpect(status().isBadRequest())
                .andReturn();

        assertThat(json.readTree(result.getResponse().getContentAsString(StandardCharsets.UTF_8))
                .get("message").asText()).contains("缺少站点标识");
    }

    @Test
    @DisplayName("GET 详情：站点参数从 X-Project 透传给服务层")
    void detailPassesHeaderProjectToService() throws Exception {
        when(service.detail(7L, "MTN-Ghana")).thenReturn(detailRsp());

        mockMvc.perform(get("/api/indicators/7").header("X-Project", "MTN-Ghana"))
                .andExpect(status().isOk());
    }

    private static Set<String> fieldNames(JsonNode node) {
        Set<String> names = new TreeSet<>();
        node.fieldNames().forEachRemaining(names::add);
        return names;
    }

    private static IndicatorRsp summaryRsp() {
        return new IndicatorRsp(7L, "新客opt-in注册成功率", "口径：注册成功数 / 发起注册数",
                IndicatorKind.NUMERIC, Grain.DAILY, "每日08:00", "MTN-Uganda",
                "mfs_lending_api_v101_vw", "etl/ug/reg_success_rate.sql", IndicatorStatus.ONLINE,
                new BigDecimal("98.5"), "%", "运营", List.of("漏斗", "核心"),
                IndicatorVisibility.PUBLISHED, 2, LocalDateTime.of(2026, 9, 21, 9, 30));
    }

    private static IndicatorDetailRsp detailRsp() {
        return new IndicatorDetailRsp(7L, "新客opt-in注册成功率", "口径：注册成功数 / 发起注册数",
                IndicatorKind.NUMERIC, Grain.DAILY, "每日08:00", "MTN-Uganda",
                "mfs_lending_api_v101_vw", "etl/ug/reg_success_rate.sql", IndicatorStatus.ONLINE,
                new BigDecimal("98.5"), "%", "运营", List.of("漏斗"),
                IndicatorVisibility.PUBLISHED, 1, LocalDateTime.of(2026, 9, 21, 9, 30),
                List.of(new IndicatorPointRsp("2026-09-21", new BigDecimal("98.5"))),
                List.of(11L),
                "-- 口径 SQL",
                new IndicatorLineageRsp(List.of("mfs_lending_api_v101_vw"), List.of()),
                new IndicatorCheckRsp(true, "本地权威层就绪", CheckSource.LOCAL_CHAIN,
                        LocalDateTime.of(2026, 9, 22, 10, 0)));
    }
}

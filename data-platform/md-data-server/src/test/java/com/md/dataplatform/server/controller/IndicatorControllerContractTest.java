package com.md.dataplatform.server.controller;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.SerializationFeature;
import com.fasterxml.jackson.datatype.jsr310.JavaTimeModule;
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
import org.springframework.http.codec.json.Jackson2JsonDecoder;
import org.springframework.http.codec.json.Jackson2JsonEncoder;
import org.springframework.http.converter.json.Jackson2ObjectMapperBuilder;
import org.springframework.test.web.reactive.server.WebTestClient;

import java.math.BigDecimal;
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

/**
 * 前后端契约测试：固定 md-data-hub 依赖的字段名、路径、状态码和日期格式。
 *
 * <p>使用 standalone WebTestClient，不启动容器、不连接数据库，只验证 WebFlux HTTP 层。
 */
class IndicatorControllerContractTest {

    private static final Set<String> SUMMARY_KEYS = Set.of(
            "id", "name", "desc", "type", "granularity", "freq", "project", "table", "sql",
            "status", "baseValue", "unit", "owner", "tags", "visibility", "ruleCount", "updatedAt");
    private static final Set<String> DETAIL_EXTRA_KEYS =
            Set.of("series", "ruleIds", "sqlText", "lineage", "lastCheck");

    private final ObjectMapper json = Jackson2ObjectMapperBuilder.json()
            .modules(new JavaTimeModule())
            .featuresToDisable(SerializationFeature.WRITE_DATES_AS_TIMESTAMPS)
            .build();
    private IndicatorService service;
    private WebTestClient client;

    @BeforeEach
    void setUp() {
        service = mock(IndicatorService.class);
        client = WebTestClient.bindToController(new IndicatorController(service))
                .controllerAdvice(new DataPlatformExceptionHandler())
                .httpMessageCodecs(configurer -> {
                    configurer.defaultCodecs().jackson2JsonEncoder(new Jackson2JsonEncoder(json));
                    configurer.defaultCodecs().jackson2JsonDecoder(new Jackson2JsonDecoder(json));
                })
                .build();
    }

    @Test
    @DisplayName("列表返回裸 JSON 数组，字段与 IndicatorSummary 完全一致")
    void listMatchesSummaryContract() {
        when(service.list("MTN-Uganda")).thenReturn(List.of(summaryRsp()));

        JsonNode array = getJson("/api/indicators?project=MTN-Uganda", "MTN-Uganda");
        assertThat(array.isArray()).isTrue();
        assertThat(array.size()).isEqualTo(1);
        JsonNode item = array.get(0);
        assertThat(fieldNames(item)).isEqualTo(SUMMARY_KEYS);
        assertThat(item.get("type").asText()).isEqualTo("NUMERIC");
        assertThat(item.get("granularity").asText()).isEqualTo("DAILY");
        assertThat(item.get("status").asText()).isEqualTo("ONLINE");
        assertThat(item.get("visibility").asText()).isEqualTo("PUBLISHED");
        assertThat(item.get("tags").isArray()).isTrue();
        assertThat(item.get("ruleCount").asInt()).isEqualTo(2);
    }

    @Test
    @DisplayName("列表在 /data/indicators 前缀下同样可用（直连服务与运维脚本用）")
    void listAlsoServedUnderDataPrefix() {
        when(service.list("MTN-Uganda")).thenReturn(List.of());
        client.get().uri("/data/indicators")
                .header("X-Project", "MTN-Uganda")
                .exchange().expectStatus().isOk();
    }

    @Test
    @DisplayName("详情字段 = 列表字段 + 5 个详情专属字段，嵌套结构也对得上")
    void detailMatchesDetailContract() {
        when(service.detail(eq(7L), any())).thenReturn(detailRsp());
        JsonNode node = getJson("/api/indicators/7", "MTN-Uganda");
        Set<String> expected = new LinkedHashSet<>(SUMMARY_KEYS);
        expected.addAll(DETAIL_EXTRA_KEYS);
        assertThat(fieldNames(node)).isEqualTo(expected);
        assertThat(fieldNames(node.get("lineage"))).isEqualTo(Set.of("upstream", "downstream"));
        assertThat(fieldNames(node.get("lastCheck")))
                .containsExactlyInAnyOrder("ok", "note", "source", "at");
        assertThat(fieldNames(node.get("series").get(0))).isEqualTo(Set.of("at", "value"));
        assertThat(node.get("ruleIds").get(0).asLong()).isEqualTo(11L);
    }

    @Test
    @DisplayName("时间字段是 ISO 字符串而不是数字数组 —— 前端用 Date.parse 解析")
    void timestampsAreIsoStrings() {
        when(service.list("MTN-Uganda")).thenReturn(List.of(summaryRsp()));
        JsonNode item = getJson("/api/indicators", "MTN-Uganda").get(0);
        assertThat(item.get("updatedAt").isTextual()).isTrue();
        assertThat(item.get("updatedAt").asText()).startsWith("2026-09-21T09:30");
    }

    @Test
    @DisplayName("删除返回非空 JSON 体：前端 deleteIndicator 一定会 response.json()")
    void deleteReturnsJsonBody() {
        JsonNode body = client.delete().uri("/api/indicators/7")
                .header("X-Project", "MTN-Uganda")
                .exchange().expectStatus().isOk()
                .expectBody(JsonNode.class).returnResult().getResponseBody();
        assertThat(body.get("deleted").asBoolean()).isTrue();
    }

    @Test
    @DisplayName("自检返回 { ok, note }：抽屉用 note 直接弹消息")
    void checkReturnsOkAndNote() {
        when(service.check(eq(7L), any(), any())).thenReturn(
                new IndicatorCheckRsp(true, "本地权威层就绪", CheckSource.LOCAL_CHAIN,
                        LocalDateTime.of(2026, 9, 22, 10, 0)));
        JsonNode node = client.post().uri("/api/indicators/7/check")
                .header("X-Project", "MTN-Uganda")
                .exchange().expectStatus().isOk()
                .expectBody(JsonNode.class).returnResult().getResponseBody();
        assertThat(node.get("ok").asBoolean()).isTrue();
        assertThat(node.get("note").asText()).isEqualTo("本地权威层就绪");
    }

    @Test
    @DisplayName("错误响应体用 message 字段 —— 前端 readApiError 只认 error/message")
    void errorBodyUsesMessageField() {
        when(service.detail(eq(404L), any())).thenThrow(
                new BizException(404, "指标不存在：#404"));
        client.get().uri("/api/indicators/404")
                .header("X-Project", "MTN-Uganda")
                .exchange().expectStatus().isNotFound()
                .expectBody().jsonPath("$.message").isEqualTo("指标不存在：#404")
                .jsonPath("$.code").isEqualTo(404)
                .jsonPath("$.path").isEqualTo("/api/indicators/404");
    }

    @Test
    @DisplayName("冲突（删除被引用 / 编辑口径）返回 409，前端会把它当成错误弹出来")
    void conflictIsNotSwallowedAsSuccess() {
        doThrow(new BizException(409, "指标被 1 条启用规则引用，请先解除引用"))
                .when(service).delete(eq(7L), any());
        client.delete().uri("/api/indicators/7")
                .header("X-Project", "MTN-Uganda")
                .exchange().expectStatus().isEqualTo(409)
                .expectBody().jsonPath("$.message").value(message ->
                        assertThat(String.valueOf(message)).contains("请先解除引用"));
    }

    @Test
    @DisplayName("两处站点不一致时直接拒绝，且错误里能看出是站点写串了")
    void mismatchedProjectIsRejected() {
        client.get().uri("/api/indicators?project=MTN-Ghana")
                .header("X-Project", "MTN-Uganda")
                .exchange().expectStatus().isBadRequest()
                .expectBody().jsonPath("$.message").value(message ->
                        assertThat(String.valueOf(message)).contains("站点标识不一致"));
    }

    @Test
    @DisplayName("站点缺失时返回 400（校验在服务层，控制器负责映射状态码）")
    void missingProjectIsRejected() {
        when(service.list(null)).thenThrow(
                new BizException(400, "缺少站点标识：请带 X-Project 请求头"));
        client.get().uri("/api/indicators")
                .exchange().expectStatus().isBadRequest()
                .expectBody().jsonPath("$.message").value(message ->
                        assertThat(String.valueOf(message)).contains("缺少站点标识"));
    }

    @Test
    @DisplayName("GET 详情：站点参数从 X-Project 透传给服务层")
    void detailPassesHeaderProjectToService() {
        when(service.detail(7L, "MTN-Ghana")).thenReturn(detailRsp());

        client.get().uri("/api/indicators/7").header("X-Project", "MTN-Ghana")
                .exchange().expectStatus().isOk();
    }

    private JsonNode getJson(String path, String project) {
        return client.get().uri(path).header("X-Project", project)
                .exchange().expectStatus().isOk()
                .expectBody(JsonNode.class).returnResult().getResponseBody();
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
                List.of(11L), "-- 口径 SQL",
                new IndicatorLineageRsp(List.of("mfs_lending_api_v101_vw"), List.of()),
                new IndicatorCheckRsp(true, "本地权威层就绪", CheckSource.LOCAL_CHAIN,
                        LocalDateTime.of(2026, 9, 22, 10, 0)));
    }
}

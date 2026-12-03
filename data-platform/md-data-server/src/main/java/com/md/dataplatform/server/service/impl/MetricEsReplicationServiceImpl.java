package com.md.dataplatform.server.service.impl;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.md.dataplatform.model.metric.Grain;
import com.md.dataplatform.model.metric.MetricFactRow;
import com.md.dataplatform.model.metric.MetricSyncCursor;
import com.md.dataplatform.model.metric.SyncOutcome;
import com.md.dataplatform.model.metric.SyncTarget;
import com.md.dataplatform.server.config.MetricSyncProperties;
import com.md.dataplatform.server.config.MetricSyncProperties.Es;
import com.md.dataplatform.server.config.RegionRegistry;
import com.md.dataplatform.server.repository.MetricFactRepository;
import com.md.dataplatform.server.repository.MetricSyncCursorRepository;
import com.md.dataplatform.server.service.MetricEsReplicationService;
import com.md.dataplatform.server.util.RegionTimeZones;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.stereotype.Service;
import org.springframework.web.client.RestClient;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Consumer;

/**
 * 链路②实现：本地 MySQL → 本地 ES。
 *
 * <p>要点：
 *
 * <ul>
 *   <li><b>游标是 {@code updated_at}</b>，不是主键区间。它天然覆盖"老行被改了"（补数、口径修正），
 *       而自增主键区间只会往前搬新行、永远看不到历史行被改。</li>
 *   <li><b>文档 {@code _id} 用业务键</b>，于是重复搬运是覆盖而非新增 —— 边界行重复拉取无害。</li>
 *   <li><b>按 {@code stat_date} 分桶、写各自日索引</b>，与"补数 = 删那天的索引重建"的运维动作对齐。</li>
 *   <li>失败**不推进游标**，与链路①同一条纪律。</li>
 * </ul>
 */
@Service
public class MetricEsReplicationServiceImpl implements MetricEsReplicationService {

    private static final Logger logger = LoggerFactory.getLogger(MetricEsReplicationServiceImpl.class);
    private static final DateTimeFormatter INDEX_SUFFIX = DateTimeFormatter.ofPattern("yyyyMMdd");
    private static final DateTimeFormatter ES_DATE = DateTimeFormatter.ISO_LOCAL_DATE;

    private final RestClient restClient;
    private final ObjectMapper objectMapper;
    private final MetricSyncProperties properties;
    private final RegionRegistry regionRegistry;
    private final MetricFactRepository factRepository;
    private final MetricSyncCursorRepository cursorRepository;

    /** 本次进程内已确认存在的索引，避免每批都发 HEAD。 */
    private final Set<String> ensuredIndexes = ConcurrentHashMap.newKeySet();

    public MetricEsReplicationServiceImpl(RestClient metricSyncRestClient,
                                          ObjectMapper objectMapper,
                                          MetricSyncProperties properties,
                                          RegionRegistry regionRegistry,
                                          MetricFactRepository factRepository,
                                          MetricSyncCursorRepository cursorRepository) {
        this.restClient = metricSyncRestClient;
        this.objectMapper = objectMapper;
        this.properties = properties;
        this.regionRegistry = regionRegistry;
        this.factRepository = factRepository;
        this.cursorRepository = cursorRepository;
    }

    @Override
    public SyncOutcome replicate(String projectCode, Grain grain) {
        Es es = properties.getEs();
        if (!es.isEnabled()) {
            return new SyncOutcome(projectCode, grain, SyncTarget.MYSQL_TO_ES, 0, 0, false,
                    "SKIPPED", "链路②未启用（data-platform.metric-sync.es.enabled=false），报表层暂不更新");
        }

        ZoneId zone = regionRegistry.zone(projectCode);
        MetricSyncCursor cursor = cursorRepository.findOrInit(projectCode, grain, SyncTarget.MYSQL_TO_ES);
        cursor.markStarted("es-" + projectCode + "-" + grain.name() + "-" + LocalDateTime.now(), LocalDateTime.now());
        cursorRepository.save(cursor);

        try {
            List<MetricFactRow> rows = factRepository.findChangedSince(
                    projectCode, grain, cursor.getCursorTime(), properties.getEsSyncLimit());

            if (rows.isEmpty()) {
                cursor.markSuccess(null, 0, LocalDateTime.now());
                cursorRepository.save(cursor);
                return new SyncOutcome(projectCode, grain, SyncTarget.MYSQL_TO_ES, 0, 0, false,
                        "SUCCESS", "无变更行");
            }

            Map<LocalDate, List<MetricFactRow>> byDay = new TreeMap<>();
            for (MetricFactRow row : rows) {
                byDay.computeIfAbsent(row.getStatDate(), key -> new ArrayList<>()).add(row);
            }

            int indexed = 0;
            for (Map.Entry<LocalDate, List<MetricFactRow>> entry : byDay.entrySet()) {
                String index = indexName(es, entry.getKey());
                ensureIndex(index, es);
                indexed += bulkIndex(index, entry.getValue(), zone, es);
            }

            LocalDateTime newCursor = rows.stream()
                    .map(MetricFactRow::getUpdatedAt)
                    .filter(java.util.Objects::nonNull)
                    .max(LocalDateTime::compareTo)
                    .orElse(cursor.getCursorTime());
            cursor.markSuccess(newCursor, indexed, LocalDateTime.now());
            cursorRepository.save(cursor);

            String message = "搬运 " + indexed + " 行到 " + byDay.size() + " 个日索引";
            logger.info("[ES 复制] {} {} {}", projectCode, grain, message);
            return new SyncOutcome(projectCode, grain, SyncTarget.MYSQL_TO_ES,
                    rows.size(), indexed, false, "SUCCESS", message);

        } catch (RuntimeException e) {
            String message = e.getClass().getSimpleName() + ": " + e.getMessage();
            logger.error("[ES 复制] {} {} 失败，游标保持不变（报表层会滞后，但不影响告警）",
                    projectCode, grain, e);
            cursor.markFailed("FAILED", message, LocalDateTime.now());
            cursorRepository.save(cursor);
            return new SyncOutcome(projectCode, grain, SyncTarget.MYSQL_TO_ES, 0, 0, false, "FAILED", message);
        }
    }

    private String indexName(Es es, LocalDate statDate) {
        return es.getIndexPrefix() + "-" + statDate.format(INDEX_SUFFIX);
    }

    /**
     * 确保日索引存在。索引由 {@code metric_fact_index_template.json} 自动套用 mapping，
     * 所以这里只建空索引，不重复声明字段 —— mapping 的唯一来源是那份模板。
     */
    private void ensureIndex(String index, Es es) {
        if (ensuredIndexes.contains(index)) {
            return;
        }
        Integer status = restClient.head()
                .uri(es.getBaseUrl() + "/" + index)
                .headers(authHeaders(es))
                .exchange((request, response) -> response.getStatusCode().value());

        if (status == null || status == 404) {
            restClient.put()
                    .uri(es.getBaseUrl() + "/" + index)
                    .headers(authHeaders(es))
                    .retrieve()
                    .toBodilessEntity();
            logger.info("[ES 复制] 已创建日索引 {}", index);
        } else if (status >= 300) {
            throw new IllegalStateException("探测 ES 索引 " + index + " 失败，HTTP " + status);
        }
        ensuredIndexes.add(index);
    }

    private int bulkIndex(String index, List<MetricFactRow> rows, ZoneId zone, Es es) {
        StringBuilder ndjson = new StringBuilder(rows.size() * 512);
        for (MetricFactRow row : rows) {
            try {
                ndjson.append("{\"index\":{\"_index\":\"").append(index)
                        .append("\",\"_id\":\"").append(row.businessKey()).append("\"}}\n");
                ndjson.append(objectMapper.writeValueAsString(toDocument(row, zone))).append('\n');
            } catch (Exception e) {
                throw new IllegalStateException("构造 ES 文档失败: " + row.businessKey(), e);
            }
        }

        String response = restClient.post()
                .uri(es.getBaseUrl() + "/" + index + "/_bulk?refresh=false")
                .contentType(MediaType.parseMediaType("application/x-ndjson"))
                .headers(authHeaders(es))
                .body(ndjson.toString())
                .retrieve()
                .body(String.class);

        assertNoBulkErrors(index, response);
        return rows.size();
    }

    /**
     * {@code _bulk} 即使部分文档失败也返回 HTTP 200，错误藏在 {@code errors} 里。
     * 不检查这个字段就等于"写入失败了但同步报成功" —— 报表会长期缺数据且无人知晓。
     */
    private void assertNoBulkErrors(String index, String response) {
        if (response == null || response.isBlank()) {
            throw new IllegalStateException("ES _bulk 返回空响应（索引 " + index + "）");
        }
        JsonNode root;
        try {
            root = objectMapper.readTree(response);
        } catch (Exception e) {
            throw new IllegalStateException("ES _bulk 响应无法解析（索引 " + index + "）: " + response, e);
        }
        if (root.path("errors").asBoolean(false)) {
            throw new IllegalStateException("ES _bulk 存在失败文档（索引 " + index + "），首条错误: "
                    + firstError(root.path("items")));
        }
    }

    private static String firstError(JsonNode items) {
        for (JsonNode item : items) {
            JsonNode error = item.path("index").path("error");
            if (!error.isMissingNode()) {
                return error.toString();
            }
        }
        return "(未在 items 中找到 error 明细)";
    }

    /**
     * 事实行 → ES 文档。
     *
     * <p>两条刻意约定：
     * <ul>
     *   <li>时间写成**带偏移的 ISO**（如 {@code 2026-09-22T00:00:00+03:00}）。
     *       mapping 用的是 strict_date_optional_time，写成无偏移的字符串会直接报错 ——
     *       这是防呆：无偏移时间会被 ES 静默当成 UTC，Uganda 的业务日会整体前移 3 小时。</li>
     *   <li>null 值**整个字段不发**，不发 {@code null}。缺失与 0 必须能区分。</li>
     * </ul>
     */
    private Map<String, Object> toDocument(MetricFactRow row, ZoneId zone) {
        Map<String, Object> doc = new LinkedHashMap<>();
        doc.put("stat_date", row.getStatDate().format(ES_DATE));
        doc.put("project_code", row.getProjectCode());
        doc.put("metric_code", row.getMetricCode());
        doc.put("grain", row.getGrain().name());
        doc.put("stat_time", esTimestamp(row.getStatTime(), zone));
        doc.put("dim_channel", row.getDimChannel());
        doc.put("dim_customer_segment", row.getDimCustomerSegment());
        putIfPresent(doc, "value_num", row.getValueNum());
        putIfPresent(doc, "value_code", row.getValueCode());
        putIfPresent(doc, "numerator", row.getNumerator());
        putIfPresent(doc, "denominator", row.getDenominator());
        putIfPresent(doc, "etl_batch_id", row.getEtlBatchId());
        putIfPresent(doc, "calc_version", row.getCalcVersion());
        putIfPresent(doc, "etl_time", row.getEtlTime() == null ? null : esTimestamp(row.getEtlTime(), zone));
        doc.put("metric_name", row.getMetricName());
        putIfPresent(doc, "domain_code", row.getDomainCode());
        doc.put("value_type", row.getValueType());
        doc.put("agg_type", row.getAggType());
        putIfPresent(doc, "unit", row.getUnit());
        doc.put("scale", row.getScale());
        return doc;
    }

    private static String esTimestamp(LocalDateTime localWallClock, ZoneId zone) {
        return RegionTimeZones.toIsoOffsetString(localWallClock, zone);
    }

    private static void putIfPresent(Map<String, Object> doc, String key, Object value) {
        if (value != null) {
            doc.put(key, value);
        }
    }

    private static Consumer<HttpHeaders> authHeaders(Es es) {
        return headers -> {
            if (es.getUsername() != null && !es.getUsername().isBlank()) {
                headers.setBasicAuth(es.getUsername(), es.getPassword() == null ? "" : es.getPassword());
            }
        };
    }
}

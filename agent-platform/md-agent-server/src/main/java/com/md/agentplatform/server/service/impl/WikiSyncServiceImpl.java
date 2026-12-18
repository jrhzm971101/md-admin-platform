package com.md.agentplatform.server.service.impl;

import co.elastic.clients.elasticsearch.ElasticsearchClient;
import co.elastic.clients.elasticsearch._types.FieldValue;
import co.elastic.clients.elasticsearch._types.query_dsl.Query;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.md.agentplatform.model.rag.RagDocument;
import com.md.agentplatform.model.rag.RagIngestionResult;
import com.md.agentplatform.model.rag.WikiSyncResult;
import com.md.agentplatform.model.rag.response.WikiSyncStatusView;
import com.md.agentplatform.server.config.ConfluenceProperties;
import com.md.agentplatform.server.config.RagProperties;
import com.md.agentplatform.server.config.RrfProperties;
import com.md.agentplatform.server.rag.RagIndexRequest;
import com.md.agentplatform.server.rag.RagChunk;
import com.md.agentplatform.server.rag.RagIndexer;
import com.md.agentplatform.server.rag.RagTextUtils;
import com.md.agentplatform.server.service.WikiSyncService;
import com.md.agentplatform.server.tools.AiTool;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.dao.EmptyResultDataAccessException;
import org.springframework.http.HttpEntity;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.http.client.SimpleClientHttpRequestFactory;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.core.task.TaskExecutor;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.stereotype.Service;
import org.springframework.web.client.RestTemplate;
import org.springframework.web.util.UriComponentsBuilder;

import java.nio.charset.StandardCharsets;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Base64;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * Confluence Wiki 全量/增量同步。
 *
 * <p>页面使用稳定文档 ID，更新时先写入新 chunk，再清理该页面的旧 chunk；
 * 全量同步全部成功后才清理本轮未出现的页面，避免同步失败时先删后建。
 */
@Service
public class WikiSyncServiceImpl implements WikiSyncService {

    private static final Logger log = LoggerFactory.getLogger(WikiSyncServiceImpl.class);
    private static final DateTimeFormatter API_TIME = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm");

    private final ConfluenceProperties confluence;
    private final RagProperties ragProperties;
    private final RrfProperties rrfProperties;
    private final RagIndexer indexer;
    private final JdbcTemplate jdbcTemplate;
    private final ElasticsearchClient esClient;
    private final TaskExecutor taskExecutor;
    private final ObjectMapper objectMapper = new ObjectMapper();
    private final RestTemplate restTemplate;
    private final AtomicBoolean running = new AtomicBoolean(false);

    private volatile String lastSyncAt;
    private volatile String lastSyncStatus = "NEVER";
    private volatile String lastSyncMessage = "尚未同步";

    public WikiSyncServiceImpl(
            ConfluenceProperties confluence,
            RagProperties ragProperties,
            RrfProperties rrfProperties,
            RagIndexer indexer,
            JdbcTemplate jdbcTemplate,
            ElasticsearchClient esClient,
            @Qualifier("agentExecutor") TaskExecutor taskExecutor) {
        this.confluence = confluence;
        this.ragProperties = ragProperties;
        this.rrfProperties = rrfProperties;
        this.indexer = indexer;
        this.jdbcTemplate = jdbcTemplate;
        this.esClient = esClient;
        this.taskExecutor = taskExecutor;
        SimpleClientHttpRequestFactory factory = new SimpleClientHttpRequestFactory();
        factory.setConnectTimeout(confluence.getRequestTimeoutMs());
        factory.setReadTimeout(confluence.getRequestTimeoutMs());
        this.restTemplate = new RestTemplate(factory);
    }

    @Override
    public WikiSyncResult sync(boolean full) {
        if (!running.compareAndSet(false, true)) {
            return new WikiSyncResult(false, "RUNNING", 0, 0, 0, 0, 0,
                    0, "Wiki 同步正在执行，请勿重复触发");
        }
        try {
            return executeSync(full);
        } finally {
            running.set(false);
        }
    }

    @Override
    public WikiSyncStatusView trigger(boolean full) {
        if (!running.compareAndSet(false, true)) {
            return status();
        }
        lastSyncStatus = "RUNNING";
        lastSyncMessage = full ? "全量同步中" : "检查增量更新中";
        try {
            taskExecutor.execute(() -> {
                try {
                    executeSync(full);
                } finally {
                    running.set(false);
                }
            });
        } catch (RuntimeException e) {
            running.set(false);
            lastSyncStatus = "FAILED";
            lastSyncMessage = "同步任务提交失败: " + e.getMessage();
            throw e;
        }
        return status();
    }

    private WikiSyncResult executeSync(boolean full) {
        long startedAt = System.currentTimeMillis();
        LocalDateTime startedTime = LocalDateTime.now();
        String runId = "wiki-" + startedTime.format(DateTimeFormatter.ofPattern("yyyyMMddHHmmss"))
                + "-" + Long.toHexString(startedAt);
        lastSyncStatus = "RUNNING";
        lastSyncMessage = full ? "全量同步中" : "检查增量更新中";

        try {
            LocalDateTime previousSync = full ? null : lastSyncTime();
            boolean runFull = full || previousSync == null;
            log.info("[RAG Wiki] 开始{}同步 runId={}", runFull ? "全量" : "增量", runId);

            List<Space> spaces = fetchSpaces();
            if (spaces.isEmpty()) {
                return finish(false, runFull, 0, 0, 0, 0, 0,
                        startedAt, "没有找到可同步的 Wiki 空间");
            }

            int pagesProcessed = 0;
            int chunksIndexed = 0;
            int pagesSkipped = 0;
            int pagesFailed = 0;
            Set<String> processedSpaceKeys = new LinkedHashSet<>();

            for (Space space : spaces) {
                processedSpaceKeys.add(space.key());
                List<JsonNode> pages = runFull
                        ? fetchAllPages(space.key())
                        : fetchChangedPages(space.key(), previousSync);
                log.info("[RAG Wiki] space={} {} pages={}",
                        space.key(), runFull ? "全量" : "增量", pages.size());

                for (JsonNode page : pages) {
                    pagesProcessed++;
                    try {
                        RagIngestionResult result = indexPage(page, space, runId);
                        if (result.success()) {
                            chunksIndexed += result.chunksIndexed();
                        } else if (result.chunksIndexed() == 0
                                && "没有可入库的文本片段".equals(result.message())) {
                            pagesSkipped++;
                        } else {
                            pagesFailed++;
                        }
                    } catch (Exception e) {
                        pagesFailed++;
                        log.warn("[RAG Wiki] 页面同步失败 id={} title={}: {}",
                                page.path("id").asText(), page.path("title").asText(),
                                e.getMessage(), e);
                    }
                }
                sleep(confluence.getRequestIntervalMs());
            }

            if (runFull && pagesFailed == 0) {
                cleanupStaleWikiDocuments(runId, processedSpaceKeys);
            }
            boolean success = pagesFailed == 0;
            if (success) {
                saveSyncTime(startedTime);
            }
            return finish(success, runFull, spaces.size(), pagesProcessed,
                    chunksIndexed, pagesSkipped, pagesFailed, startedAt,
                    success ? "同步完成" : "部分页面同步失败，保留旧索引并等待下次重试");
        } catch (Exception e) {
            log.error("[RAG Wiki] 同步失败 runId={}", runId, e);
            return finish(false, full, 0, 0, 0, 0, 0, startedAt,
                    "同步失败: " + e.getMessage());
        }
    }

    @Override
    public WikiSyncStatusView status() {
        if (!"NEVER".equals(lastSyncStatus) && !"RUNNING".equals(lastSyncStatus)) {
            return new WikiSyncStatusView(
                    running.get(), lastSyncAt, lastSyncStatus, lastSyncMessage);
        }
        LocalDateTime stored = lastSyncTime();
        return new WikiSyncStatusView(
                running.get(),
                stored == null ? lastSyncAt : stored.toString(),
                lastSyncStatus,
                lastSyncMessage);
    }

    private WikiSyncResult finish(
            boolean success, boolean full, int spaces, int pages, int chunks,
            int skipped, int failed, long startedAt, String message) {
        lastSyncAt = LocalDateTime.now().format(DateTimeFormatter.ISO_LOCAL_DATE_TIME);
        lastSyncStatus = success ? "SUCCESS" : "FAILED";
        lastSyncMessage = message;
        WikiSyncResult result = new WikiSyncResult(
                success,
                full ? "FULL" : "INCREMENTAL",
                spaces, pages, chunks, skipped, failed,
                System.currentTimeMillis() - startedAt, message);
        log.info("[RAG Wiki] 同步结束 {}", result);
        return result;
    }

    private RagIngestionResult indexPage(JsonNode page, Space space, String runId) {
        String confluenceId = page.path("id").asText();
        String title = page.path("title").asText("未命名页面");
        String html = page.path("body").path("storage").path("value").asText("");
        String text = AiTool.cleanText(RagTextUtils.confluenceHtmlToText(html));
        if (text.isBlank()) {
            return new RagIngestionResult(
                    false, "wiki_" + confluenceId, title, 0, "没有可入库的文本片段");
        }
        List<String> chunks = RagTextUtils.splitText(
                text, ragProperties.getChunkSize(), ragProperties.getChunkOverlap());
        if (chunks.isEmpty()) {
            return new RagIngestionResult(
                    false, "wiki_" + confluenceId, title, 0, "没有可入库的文本片段");
        }

        String spaceName = page.path("space").path("name").asText(space.name());
        String sourceName = spaceName + " - " + title;
        String webui = page.path("_links").path("webui").asText("");
        String sourceUrl = webui.isBlank()
                ? trimSlash(confluence.getBaseUrl())
                        + "/pages/viewpage.action?pageId=" + confluenceId
                : trimSlash(confluence.getBaseUrl()) + webui;
        String visibility = RagDocument.VISIBILITY_PUBLIC.equalsIgnoreCase(confluence.getVisibility())
                ? RagDocument.VISIBILITY_PUBLIC
                : RagDocument.VISIBILITY_PRIVATE;

        String lastModified = page.path("version").path("when").asText("");
        RagIndexRequest request = RagIndexRequest.builder()
                .parentDocId("wiki_" + confluenceId)
                .titleBase(sourceName)
                .sourceName(sourceName)
                .sourceUrl(sourceUrl)
                .channel("wiki")
                .docType("wiki")
                .mediaType("confluence_page")
                .ownerUserId("confluence")
                .visibility(visibility)
                .allowedUserKeys(List.of())
                .allowedGroupNames(List.of())
                .syncRunId(runId)
                .chunks(chunks.stream().map(RagChunk::text).toList())
                .confluenceId(confluenceId)
                .spaceKey(space.key())
                .spaceId(space.id())
                .spaceName(spaceName)
                .versionNumber(page.path("version").path("number").asText(""))
                .lastModified(lastModified.isBlank() ? null : lastModified)
                .build();
        return indexer.index(request);
    }

    private List<Space> fetchSpaces() {
        List<Space> spaces = new ArrayList<>();
        Set<String> wanted = new LinkedHashSet<>(confluence.getSyncSpaceKeys());
        int start = 0;
        while (true) {
            String url = UriComponentsBuilder.fromHttpUrl(trimSlash(confluence.getBaseUrl()))
                    .path("/rest/api/space")
                    .queryParam("type", "global")
                    .queryParam("status", "current")
                    .queryParam("start", start)
                    .queryParam("limit", Math.max(1, confluence.getPageSize()))
                    .toUriString();
            JsonNode body = getJson(url);
            JsonNode results = body.path("results");
            if (!results.isArray() || results.isEmpty()) {
                break;
            }
            for (JsonNode item : results) {
                String key = item.path("key").asText();
                if (wanted.isEmpty() || wanted.contains(key)) {
                    spaces.add(new Space(
                            item.path("id").asText(),
                            key,
                            item.path("name").asText(key)));
                }
            }
            if (body.path("_links").path("next").isMissingNode()) {
                break;
            }
            start += results.size();
            sleep(confluence.getRequestIntervalMs());
        }
        return spaces;
    }

    private List<JsonNode> fetchAllPages(String spaceKey) {
        List<JsonNode> pages = new ArrayList<>();
        int start = 0;
        while (true) {
            String url = UriComponentsBuilder.fromHttpUrl(trimSlash(confluence.getBaseUrl()))
                    .path("/rest/api/content")
                    .queryParam("spaceKey", spaceKey)
                    .queryParam("type", "page")
                    .queryParam("expand", "body.storage,space,version")
                    .queryParam("start", start)
                    .queryParam("limit", Math.max(1, confluence.getPageSize()))
                    .toUriString();
            JsonNode body = getJson(url);
            JsonNode results = body.path("results");
            if (!results.isArray() || results.isEmpty()) {
                break;
            }
            results.forEach(pages::add);
            if (body.path("_links").path("next").isMissingNode()) {
                break;
            }
            start += results.size();
            sleep(confluence.getRequestIntervalMs());
        }
        return pages;
    }

    private List<JsonNode> fetchChangedPages(String spaceKey, LocalDateTime since) {
        String cql = String.format(
                "type=page AND space=\"%s\" AND lastmodified >= \"%s\"",
                spaceKey, since.format(API_TIME));
        return searchByCql(cql);
    }

    private List<JsonNode> searchByCql(String cql) {
        List<JsonNode> pages = new ArrayList<>();
        int start = 0;
        while (true) {
            String url = UriComponentsBuilder.fromHttpUrl(trimSlash(confluence.getBaseUrl()))
                    .path("/rest/api/content/search")
                    .queryParam("cql", cql)
                    .queryParam("expand", "body.storage,space,version")
                    .queryParam("start", start)
                    .queryParam("limit", Math.max(1, confluence.getPageSize()))
                    .build()
                    .encode()
                    .toUriString();
            JsonNode body = getJson(url);
            JsonNode results = body.path("results");
            if (!results.isArray() || results.isEmpty()) {
                break;
            }
            results.forEach(pages::add);
            if (body.path("_links").path("next").isMissingNode()) {
                break;
            }
            start += results.size();
            sleep(confluence.getRequestIntervalMs());
        }
        return pages;
    }

    private JsonNode getJson(String url) {
        HttpHeaders headers = new HttpHeaders();
        headers.setAccept(List.of(MediaType.APPLICATION_JSON));
        headers.set(HttpHeaders.AUTHORIZATION, basicAuth());
        ResponseEntity<String> response = restTemplate.exchange(
                url, HttpMethod.GET, new HttpEntity<>(headers), String.class);
        if (!response.getStatusCode().is2xxSuccessful() || response.getBody() == null) {
            throw new IllegalStateException("Confluence 请求失败 HTTP " + response.getStatusCode());
        }
        try {
            return objectMapper.readTree(response.getBody());
        } catch (Exception e) {
            throw new IllegalStateException("Confluence 返回内容不是合法 JSON", e);
        }
    }

    private String basicAuth() {
        String raw = nullToEmpty(confluence.getUsername())
                + ":" + nullToEmpty(confluence.getPassword());
        return "Basic " + Base64.getEncoder()
                .encodeToString(raw.getBytes(StandardCharsets.UTF_8));
    }

    private void cleanupStaleWikiDocuments(String runId, Set<String> spaceKeys) {
        if (spaceKeys.isEmpty()) {
            return;
        }
        try {
            Query query = Query.of(q -> q.bool(b -> b
                    .filter(f -> f.term(t -> t.field("docType").value("wiki")))
                    .filter(f -> f.terms(t -> t
                            .field("spaceKey")
                            .terms(v -> v.value(spaceKeys.stream()
                                    .map(FieldValue::of)
                                    .toList()))))
                    .mustNot(m -> m.term(t -> t.field("syncRunId").value(runId)))));
            esClient.deleteByQuery(d -> d
                    .index(rrfProperties.getIndexName())
                    .query(query));
            log.info("[RAG Wiki] 已清理本轮未出现的旧页面 spaces={} runId={}",
                    spaceKeys, runId);
        } catch (Exception e) {
            log.warn("[RAG Wiki] 清理旧 Wiki 页面失败 runId={}: {}", runId, e.getMessage());
        }
    }

    private LocalDateTime lastSyncTime() {
        try {
            return jdbcTemplate.queryForObject(
                    "SELECT last_sync_time FROM md_rag_wiki_sync_state WHERE id=1",
                    LocalDateTime.class);
        } catch (EmptyResultDataAccessException e) {
            return null;
        } catch (Exception e) {
            log.debug("[RAG Wiki] 同步状态表不可用: {}", e.getMessage());
            return null;
        }
    }

    private void saveSyncTime(LocalDateTime time) {
        try {
            jdbcTemplate.update("""
                    INSERT INTO md_rag_wiki_sync_state
                        (id, last_sync_time, last_status, last_message, updated_at)
                    VALUES (1, ?, ?, ?, CURRENT_TIMESTAMP(3))
                    ON DUPLICATE KEY UPDATE
                        last_sync_time=VALUES(last_sync_time),
                        last_status=VALUES(last_status),
                        last_message=VALUES(last_message),
                        updated_at=CURRENT_TIMESTAMP(3)
                    """, time, "SUCCESS", "同步完成");
        } catch (Exception e) {
            log.warn("[RAG Wiki] 保存同步状态失败: {}", e.getMessage());
        }
    }

    private static String trimSlash(String value) {
        String result = value == null ? "" : value.trim();
        while (result.endsWith("/")) {
            result = result.substring(0, result.length() - 1);
        }
        return result;
    }

    private static String nullToEmpty(String value) {
        return value == null ? "" : value;
    }

    private static void sleep(long milliseconds) {
        if (milliseconds <= 0) {
            return;
        }
        try {
            Thread.sleep(milliseconds);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }

    private record Space(String id, String key, String name) {
    }
}

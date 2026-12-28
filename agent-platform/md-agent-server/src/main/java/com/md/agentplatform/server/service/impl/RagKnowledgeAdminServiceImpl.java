package com.md.agentplatform.server.service.impl;

import co.elastic.clients.elasticsearch.ElasticsearchClient;
import co.elastic.clients.elasticsearch._types.SortOrder;
import co.elastic.clients.elasticsearch._types.query_dsl.Query;
import co.elastic.clients.elasticsearch.core.SearchResponse;
import co.elastic.clients.elasticsearch.core.search.Hit;
import com.md.agentplatform.model.common.response.PageResult;
import com.md.agentplatform.model.rag.response.RagChunkView;
import com.md.agentplatform.model.rag.response.RagDocumentView;
import com.md.agentplatform.model.rag.response.RagModuleStatsView;
import com.md.agentplatform.model.rag.response.WikiSyncStatusView;
import com.md.agentplatform.model.rsp.ElasticDocRsp;
import com.md.agentplatform.server.config.RrfProperties;
import com.md.agentplatform.server.rag.RagAccessControl;
import com.md.agentplatform.server.rag.ElasticsearchReadRetry;
import com.md.agentplatform.server.rag.RagResourceStorage;
import com.md.agentplatform.server.rag.RagResourceService;
import com.md.agentplatform.server.rag.RagTextUtils;
import com.md.agentplatform.server.service.RagKnowledgeAdminService;
import com.md.agentplatform.server.service.WikiSyncService;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.web.server.ResponseStatusException;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * RAG 页面管理实现：文档列表、详情、删除和概览全部直接查询 doc_vector。
 */
@Service
public class RagKnowledgeAdminServiceImpl implements RagKnowledgeAdminService {

    private static final Logger log =
            LoggerFactory.getLogger(RagKnowledgeAdminServiceImpl.class);

    private final ElasticsearchClient esClient;
    private final RrfProperties rrfProperties;
    private final RagAccessControl accessControl;
    private final RagResourceService resourceService;
    private final ObjectProvider<RagResourceStorage> storageProvider;
    private final WikiSyncService wikiSyncService;

    public RagKnowledgeAdminServiceImpl(
            ElasticsearchClient esClient,
            RrfProperties rrfProperties,
            RagAccessControl accessControl,
            RagResourceService resourceService,
            ObjectProvider<RagResourceStorage> storageProvider,
            WikiSyncService wikiSyncService) {
        this.esClient = esClient;
        this.rrfProperties = rrfProperties;
        this.accessControl = accessControl;
        this.resourceService = resourceService;
        this.storageProvider = storageProvider;
        this.wikiSyncService = wikiSyncService;
    }

    @Override
    public PageResult<RagDocumentView> listDocuments(
            String keyword, String docType, int page, int size) {
        int safePage = Math.max(1, page);
        int safeSize = Math.max(1, Math.min(size, 100));
        Query query = listQuery(keyword, docType);
        try {
            SearchResponse<ElasticDocRsp> response = ElasticsearchReadRetry.execute(
                    "documents.list", () -> esClient.search(s -> s
                    .index(rrfProperties.getIndexName())
                    .query(query)
                    .collapse(c -> c.field("parentDocId"))
                    .from((safePage - 1) * safeSize)
                    .size(safeSize)
                    .sort(so -> so.field(f -> f
                            .field("ingestedAt")
                            .order(SortOrder.Desc)))
                    .aggregations("documents", a -> a
                            .cardinality(c -> c.field("parentDocId"))),
                    ElasticDocRsp.class));
            long total = response.aggregations().get("documents").cardinality().value();
            List<RagDocumentView> items = new ArrayList<>();
            for (Hit<ElasticDocRsp> hit : response.hits().hits()) {
                ElasticDocRsp source = hit.source();
                if (source != null) {
                    items.add(toView(source));
                }
            }
            return PageResult.of(items, total, safePage, safeSize);
        } catch (Exception e) {
            throw knowledgeBaseUnavailable(e);
        }
    }

    @Override
    public RagDocumentView document(String parentDocId) {
        if (parentDocId == null || parentDocId.isBlank()) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "documentId 不能为空");
        }
        Query query = Query.of(q -> q.bool(b -> b
                .filter(accessControl.readFilter())
                .must(m -> m.term(t -> t.field("parentDocId").value(parentDocId)))));
        try {
            SearchResponse<ElasticDocRsp> response = ElasticsearchReadRetry.execute(
                    "documents.detail", () -> esClient.search(s -> s
                    .index(rrfProperties.getIndexName())
                    .query(query)
                    .collapse(c -> c.field("parentDocId"))
                    .size(1),
                    ElasticDocRsp.class));
            if (response.hits().hits().isEmpty()) {
                throw new ResponseStatusException(HttpStatus.NOT_FOUND, "文档不存在");
            }
            return toView(response.hits().hits().getFirst().source());
        } catch (ResponseStatusException e) {
            throw e;
        } catch (Exception e) {
            throw knowledgeBaseUnavailable(e);
        }
    }

    @Override
    public List<RagChunkView> chunks(String parentDocId) {
        if (parentDocId == null || parentDocId.isBlank()) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "documentId 不能为空");
        }
        Query query = Query.of(q -> q.bool(b -> b
                .filter(accessControl.readFilter())
                .must(m -> m.term(t -> t.field("parentDocId").value(parentDocId)))));
        try {
            SearchResponse<ElasticDocRsp> response = ElasticsearchReadRetry.execute(
                    "documents.chunks", () -> esClient.search(s -> s
                    .index(rrfProperties.getIndexName())
                    .query(query)
                    .sort(so -> so.field(f -> f
                            .field("chunkIndex")
                            .order(SortOrder.Asc)))
                    .size(1000),
                    ElasticDocRsp.class));
            List<RagChunkView> chunks = new ArrayList<>();
            for (Hit<ElasticDocRsp> hit : response.hits().hits()) {
                ElasticDocRsp source = hit.source();
                if (source != null) {
                    chunks.add(new RagChunkView(
                            hit.id(), source.getChunkIndex(),
                            RagTextUtils.documentTitle(
                                    source.getTitle(), source.getSourceFileName()),
                            source.getContent(),
                            resourceService.views(source.getResources())));
                }
            }
            return chunks;
        } catch (Exception e) {
            throw knowledgeBaseUnavailable(e);
        }
    }

    @Override
    public void deleteDocument(String parentDocId, String userId, boolean includeAll) {
        RagDocumentView view = document(parentDocId);
        accessControl.assertCanModify(view.ownerUserId(), userId, includeAll);
        Set<String> resourceKeys = resourceKeys(parentDocId);
        try {
            esClient.deleteByQuery(d -> d
                    .index(rrfProperties.getIndexName())
                    .query(q -> q.term(t -> t
                            .field("parentDocId")
                            .value(parentDocId))));
        } catch (Exception e) {
            throw knowledgeBaseUnavailable(e);
        }
        deleteResourceObjects(resourceKeys);
    }

    private Set<String> resourceKeys(String parentDocId) {
        RagResourceStorage storage = storageProvider.getIfAvailable();
        if (storage == null) {
            return Set.of();
        }
        Set<String> keys = new LinkedHashSet<>();
        try {
            SearchResponse<ElasticDocRsp> response = esClient.search(s -> s
                    .index(rrfProperties.getIndexName())
                    .query(q -> q.term(t -> t.field("parentDocId").value(parentDocId)))
                    .size(10_000),
                    ElasticDocRsp.class);
            for (Hit<ElasticDocRsp> hit : response.hits().hits()) {
                ElasticDocRsp source = hit.source();
                if (source == null || source.getResources() == null) {
                    continue;
                }
                source.getResources().forEach(resource -> {
                    if (resource.getStorageKey() != null) {
                        keys.add(resource.getStorageKey());
                    }
                    if (resource.getThumbnailKey() != null) {
                        keys.add(resource.getThumbnailKey());
                    }
                });
            }
        } catch (Exception e) {
            log.warn("[RAG] 删除前读取资源清单失败 parentDocId={}: {}", parentDocId, e.getMessage());
        }
        return keys;
    }

    private void deleteResourceObjects(Set<String> keys) {
        RagResourceStorage storage = storageProvider.getIfAvailable();
        if (storage == null) {
            return;
        }
        for (String key : keys) {
            try {
                storage.delete(key);
            } catch (Exception e) {
                // ES 索引已经删除；残留对象由后续对象清理任务兜底，不回滚用户已看到的删除结果。
                log.warn("[RAG] 删除 TOS 资源失败 key={}: {}", key, e.getMessage());
            }
        }
    }

    @Override
    public RagModuleStatsView stats() {
        long chunks = count(wildcardQuery(null), -1);
        long documents = count(wildcardQuery(null), 0);
        Map<String, Long> documentsByType = new LinkedHashMap<>();
        documentsByType.put("wiki", count(wildcardQuery("wiki"), 0));
        documentsByType.put("upload", count(wildcardQuery("upload"), 0));
        WikiSyncStatusView sync = wikiSyncService.status();
        return new RagModuleStatsView(
                rrfProperties.getIndexName(),
                documents,
                chunks,
                documentsByType,
                sync.running(),
                sync.lastSyncAt(),
                sync.lastSyncStatus(),
                sync.lastSyncMessage());
    }

    private long count(Query query, int mode) {
        try {
            SearchResponse<Void> response = ElasticsearchReadRetry.execute(
                    "documents.stats", () -> esClient.search(s -> {
                s.index(rrfProperties.getIndexName())
                        .query(query)
                        .size(0)
                        .trackTotalHits(t -> t.enabled(true));
                if (mode == 0) {
                    s.aggregations("documents", a -> a
                            .cardinality(c -> c.field("parentDocId")));
                }
                return s;
            }, Void.class));
            if (mode == 0) {
                return response.aggregations().get("documents").cardinality().value();
            }
            return response.hits().total() == null ? 0 : response.hits().total().value();
        } catch (Exception e) {
            throw knowledgeBaseUnavailable(e);
        }
    }

    private Query listQuery(String keyword, String docType) {
        Query access = accessControl.readFilter();
        return Query.of(q -> q.bool(b -> {
            b.filter(access);
            if (docType != null && !docType.isBlank()) {
                b.filter(f -> f.term(t -> t.field("docType").value(docType)));
            }
            if (keyword != null && !keyword.isBlank()) {
                b.must(m -> m.multiMatch(mm -> mm
                        .fields("title^2", "content", "summary", "sourceFileName")
                        .query(keyword)));
            }
            return b;
        }));
    }

    private Query wildcardQuery(String docType) {
        Query access = accessControl.readFilter();
        if (docType == null || docType.isBlank()) {
            return access;
        }
        return Query.of(q -> q.bool(b -> b
                .filter(access)
                .filter(f -> f.term(t -> t.field("docType").value(docType)))));
    }

    private static RagDocumentView toView(ElasticDocRsp source) {
        return new RagDocumentView(
                source.getParentDocId(),
                RagTextUtils.documentTitle(
                        source.getTitle(), source.getSourceFileName()),
                source.getSummary(),
                source.getSourceFileName(),
                source.getSourceUrl(),
                source.getChannel(),
                source.getDocType(),
                source.getOwnerUserId(),
                readableOwnerName(source),
                source.getVisibility(),
                source.getSpaceKey(),
                source.getSpaceName(),
                source.getLastModified(),
                source.getIngestedAt());
    }

    private static String readableOwnerName(ElasticDocRsp source) {
        if (source.getOwnerName() != null && !source.getOwnerName().isBlank()) {
            return source.getOwnerName().trim();
        }
        String ownerId = source.getOwnerUserId();
        if (ownerId != null && !ownerId.isBlank() && !ownerId.matches("\\d+")) {
            return ownerId;
        }
        return null;
    }

    private static ResponseStatusException knowledgeBaseUnavailable(Exception e) {
        log.error("[RAG] Elasticsearch 文档查询失败", e);
        return new ResponseStatusException(
                HttpStatus.SERVICE_UNAVAILABLE,
                "知识库暂时不可用: " + e.getMessage(),
                e);
    }
}

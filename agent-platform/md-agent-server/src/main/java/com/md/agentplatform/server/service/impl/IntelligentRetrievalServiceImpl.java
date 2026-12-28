package com.md.agentplatform.server.service.impl;

import co.elastic.clients.elasticsearch.ElasticsearchClient;
import co.elastic.clients.elasticsearch.core.SearchResponse;
import co.elastic.clients.elasticsearch.core.search.Hit;
import com.md.admin.observability.webflux.MdcTaskDecorator;
import com.md.agentplatform.model.rag.response.RagSearchHit;
import com.md.agentplatform.model.rsp.DoubaoEmbeddingRsp;
import com.md.agentplatform.model.rsp.ElasticDocRsp;
import com.md.agentplatform.server.config.RrfProperties;
import com.md.agentplatform.server.rag.RagAccessControl;
import com.md.agentplatform.server.rag.ElasticsearchReadRetry;
import com.md.agentplatform.server.rag.RagResourceService;
import com.md.agentplatform.server.rag.RagTextUtils;
import com.md.agentplatform.server.service.EmbeddingService;
import com.md.agentplatform.server.service.IntelligentRetrievalService;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.CompletableFuture;

/**
 * BM25 + 稀疏向量 + 稠密 kNN 的三路召回，并手写 RRF 融合。
 *
 * <p>用户身份由 Agent 的 RuntimeContext 或页面 JWT 提供；三路召回共享全量知识库。
 */
@Service
public class IntelligentRetrievalServiceImpl implements IntelligentRetrievalService {

    private static final Logger log = LoggerFactory.getLogger(IntelligentRetrievalServiceImpl.class);

    private final RrfProperties rrf;
    private final EmbeddingService embeddingService;
    private final ElasticsearchClient esClient;
    private final MdcTaskDecorator mdcTaskDecorator;
    private final RagAccessControl accessControl;
    private final RagResourceService resourceService;

    public IntelligentRetrievalServiceImpl(
            RrfProperties rrf,
            EmbeddingService embeddingService,
            ElasticsearchClient esClient,
            MdcTaskDecorator mdcTaskDecorator,
            RagAccessControl accessControl,
            RagResourceService resourceService) {
        this.rrf = rrf;
        this.embeddingService = embeddingService;
        this.esClient = esClient;
        this.mdcTaskDecorator = mdcTaskDecorator;
        this.accessControl = accessControl;
        this.resourceService = resourceService;
    }

    @Override
    public List<RagSearchHit> search(String query, String userId, int limit) {
        if (query == null || query.isBlank()) {
            throw new IllegalArgumentException("query 不能为空");
        }
        if (userId == null || userId.isBlank()) {
            throw new IllegalArgumentException("缺少可信用户身份，不能检索知识库");
        }
        int safeLimit = Math.max(1, Math.min(limit <= 0 ? rrf.getTopN() : limit, 100));

        DoubaoEmbeddingRsp embeddingRsp;
        try {
            embeddingRsp = embeddingService.getVectorByText(query);
        } catch (Exception e) {
            log.error("[RRF] 向量化失败，降级为纯 BM25 query={} err={}", query, e.getMessage());
            return rankedToSearchHits(bm25Only(query, userId), safeLimit);
        }

        long startedAt = System.currentTimeMillis();
        CompletableFuture<List<Hit<ElasticDocRsp>>> bm25Future = CompletableFuture.supplyAsync(
                mdcTaskDecorator.wrapSupplier(() -> searchBM25(query, userId)));
        CompletableFuture<List<Hit<ElasticDocRsp>>> sparseFuture = CompletableFuture.supplyAsync(
                mdcTaskDecorator.wrapSupplier(() ->
                        searchSparseVector(embeddingRsp.getSpareEmbeddings(), userId)));
        CompletableFuture<List<Hit<ElasticDocRsp>>> knnFuture = CompletableFuture.supplyAsync(
                mdcTaskDecorator.wrapSupplier(() ->
                        searchKnn(embeddingRsp.getDenseEmbeddings(), userId)));

        CompletableFuture.allOf(bm25Future, sparseFuture, knnFuture).join();

        List<RankedHit> merged = rrfMerge(
                bm25Future.join(), sparseFuture.join(), knnFuture.join());
        List<RagSearchHit> hits = rankedToSearchHits(merged, safeLimit);
        log.info("[RRF] 检索完成 user={} bm25/sparse/knn={}/{}/{} merged={} returned={} elapsed={}ms",
                userId,
                bm25Future.join().size(), sparseFuture.join().size(), knnFuture.join().size(),
                merged.size(), hits.size(), System.currentTimeMillis() - startedAt);
        return hits;
    }

    private List<RankedHit> bm25Only(String query, String userId) {
        List<Hit<ElasticDocRsp>> hits = searchBM25(query, userId);
        List<RankedHit> ranked = new ArrayList<>();
        for (int i = 0; i < hits.size(); i++) {
            ranked.add(new RankedHit(hits.get(i), 1.0 / (rrf.getRrfK() + i + 1)));
        }
        return diversify(ranked, rrf.getTopN());
    }

    private List<Hit<ElasticDocRsp>> searchBM25(String query, String userId) {
        try {
            SearchResponse<ElasticDocRsp> response = ElasticsearchReadRetry.execute(
                    "retrieval.bm25", () -> esClient.search(s -> s
                    .index(rrf.getIndexName())
                    .size(rrf.getRrfWindow())
                    .query(q -> q.bool(b -> b
                            .filter(accessControl.readFilter())
                            .must(m -> m.multiMatch(mm -> mm
                                    .fields("title^2", "content", "summary")
                                    .query(query))))),
                    ElasticDocRsp.class));
            return response.hits().hits();
        } catch (Exception e) {
            log.error("[RRF] BM25 检索失败: {}", e.getMessage(), e);
            return List.of();
        }
    }

    private List<Hit<ElasticDocRsp>> searchSparseVector(
            Map<String, Float> sparseEmbeddings, String userId) {
        if (sparseEmbeddings == null || sparseEmbeddings.isEmpty()) {
            return List.of();
        }
        try {
            SearchResponse<ElasticDocRsp> response = ElasticsearchReadRetry.execute(
                    "retrieval.sparse", () -> esClient.search(s -> s
                    .index(rrf.getIndexName())
                    .size(rrf.getRrfWindow())
                    .query(q -> q.bool(b -> b
                            .filter(accessControl.readFilter())
                            .must(m -> m.sparseVector(sv -> sv
                                    .field("summarySparse")
                                    .queryVector(sparseEmbeddings))))),
                    ElasticDocRsp.class));
            return response.hits().hits();
        } catch (Exception e) {
            log.error("[RRF] 稀疏向量检索失败: {}", e.getMessage(), e);
            return List.of();
        }
    }

    private List<Hit<ElasticDocRsp>> searchKnn(Float[] denseEmbeddings, String userId) {
        if (denseEmbeddings == null || denseEmbeddings.length == 0) {
            return List.of();
        }
        try {
            SearchResponse<ElasticDocRsp> response = ElasticsearchReadRetry.execute(
                    "retrieval.knn", () -> esClient.search(s -> s
                    .index(rrf.getIndexName())
                    .knn(k -> k
                            .field("contentDense")
                            .k(rrf.getKnnK())
                            .numCandidates(rrf.getKnnCandidates())
                            .filter(accessControl.readFilter())
                            .queryVector(Arrays.asList(denseEmbeddings))),
                    ElasticDocRsp.class));
            return response.hits().hits();
        } catch (Exception e) {
            log.error("[RRF] kNN 检索失败: {}", e.getMessage(), e);
            return List.of();
        }
    }

    private List<RankedHit> rrfMerge(
            List<Hit<ElasticDocRsp>> bm25Hits,
            List<Hit<ElasticDocRsp>> sparseHits,
            List<Hit<ElasticDocRsp>> knnHits) {
        Map<String, Double> scores = new LinkedHashMap<>();
        Map<String, Hit<ElasticDocRsp>> documents = new LinkedHashMap<>();
        accumulate(bm25Hits, scores, documents);
        accumulate(sparseHits, scores, documents);
        accumulate(knnHits, scores, documents);

        List<RankedHit> ranked = scores.entrySet().stream()
                .sorted(Map.Entry.<String, Double>comparingByValue().reversed())
                .limit((long) rrf.getTopN() * Math.max(1, rrf.getMaxChunksPerDocument()))
                .map(entry -> new RankedHit(
                        documents.get(entry.getKey()), entry.getValue()))
                .filter(item -> item.hit() != null && item.hit().source() != null)
                .toList();
        return diversify(ranked, rrf.getTopN());
    }

    private void accumulate(
            List<Hit<ElasticDocRsp>> hits,
            Map<String, Double> scores,
            Map<String, Hit<ElasticDocRsp>> documents) {
        for (int i = 0; i < hits.size(); i++) {
            Hit<ElasticDocRsp> hit = hits.get(i);
            if (hit.id() == null) {
                continue;
            }
            scores.merge(hit.id(), 1.0 / (rrf.getRrfK() + i + 1), Double::sum);
            documents.putIfAbsent(hit.id(), hit);
        }
    }

    /**
     * 同一父文档最多保留 N 个 chunk。摘要稀疏向量被所有 chunk 共享，
     * 不去重时单篇长文档很容易占满 TopN。
     */
    private List<RankedHit> diversify(List<RankedHit> ranked, int limit) {
        Map<String, Integer> perDocument = new LinkedHashMap<>();
        List<RankedHit> result = new ArrayList<>();
        for (RankedHit item : ranked) {
            String documentKey = documentKey(item.hit());
            int count = perDocument.getOrDefault(documentKey, 0);
            if (count >= rrf.getMaxChunksPerDocument()) {
                continue;
            }
            perDocument.put(documentKey, count + 1);
            result.add(item);
            if (result.size() >= limit) {
                break;
            }
        }
        return result;
    }

    private static String documentKey(Hit<ElasticDocRsp> hit) {
        ElasticDocRsp source = hit.source();
        if (source == null) {
            return Objects.toString(hit.id(), "_unknown");
        }
        if (source.getParentDocId() != null && !source.getParentDocId().isBlank()) {
            return source.getParentDocId();
        }
        return Objects.toString(hit.id(), "_unknown");
    }

    private List<RagSearchHit> toSearchHits(List<Hit<ElasticDocRsp>> hits, int limit) {
        List<RankedHit> ranked = new ArrayList<>();
        for (int i = 0; i < hits.size(); i++) {
            ranked.add(new RankedHit(hits.get(i), 1.0 / (i + 1)));
        }
        return rankedToSearchHits(ranked, limit);
    }

    private List<RagSearchHit> rankedToSearchHits(List<RankedHit> ranked, int limit) {
        List<RagSearchHit> result = new ArrayList<>();
        for (RankedHit item : ranked) {
            ElasticDocRsp source = item.hit().source();
            if (source == null) {
                continue;
            }
            result.add(new RagSearchHit(
                    item.hit().id(),
                    source.getParentDocId(),
                    RagTextUtils.documentTitle(
                            source.getTitle(), source.getSourceFileName()),
                    source.getContent(),
                    source.getSummary(),
                    source.getSourceUrl(),
                    source.getChannel(),
                    source.getDocType(),
                    source.getSpaceKey(),
                    item.score(),
                    resourceService.views(source.getResources())));
            if (result.size() >= limit) {
                break;
            }
        }
        return result;
    }

    private record RankedHit(Hit<ElasticDocRsp> hit, double score) {
    }
}

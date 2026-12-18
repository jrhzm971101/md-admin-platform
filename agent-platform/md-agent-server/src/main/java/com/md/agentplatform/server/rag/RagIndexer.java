package com.md.agentplatform.server.rag;

import co.elastic.clients.elasticsearch.ElasticsearchClient;
import co.elastic.clients.elasticsearch.core.BulkRequest;
import co.elastic.clients.elasticsearch.core.BulkResponse;
import co.elastic.clients.elasticsearch.core.bulk.BulkResponseItem;
import com.md.agentplatform.model.rag.RagDocument;
import com.md.agentplatform.model.rag.RagIngestionResult;
import com.md.agentplatform.model.rag.RagIngestionTaskStatus;
import com.md.agentplatform.server.config.RagProperties;
import com.md.agentplatform.server.config.RrfProperties;
import com.md.agentplatform.server.service.EmbeddingService;
import com.md.agentplatform.server.tools.AiTool;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * 统一的 Elasticsearch chunk 写入、摘要稀疏向量生成和旧 chunk 清理。
 */
@Component
public class RagIndexer {

    private static final Logger log = LoggerFactory.getLogger(RagIndexer.class);

    private final ElasticsearchClient esClient;
    private final EmbeddingService embeddingService;
    private final RrfProperties rrfProperties;
    private final RagProperties ragProperties;

    public RagIndexer(ElasticsearchClient esClient, EmbeddingService embeddingService,
                      RrfProperties rrfProperties, RagProperties ragProperties) {
        this.esClient = esClient;
        this.embeddingService = embeddingService;
        this.rrfProperties = rrfProperties;
        this.ragProperties = ragProperties;
    }

    public RagIngestionResult index(RagIndexRequest request) {
        return index(request, RagIngestionProgress.NOOP);
    }

    public RagIngestionResult index(
            RagIndexRequest request,
            RagIngestionProgress progress) {
        if (request == null || request.chunks() == null || request.chunks().isEmpty()) {
            return result(false, request, 0, "没有可入库的文本片段");
        }
        if (request.parentDocId() == null || request.parentDocId().isBlank()) {
            return result(false, request, 0, "parentDocId 不能为空");
        }

        List<String> chunks = new ArrayList<>();
        Set<String> chunkHashes = new HashSet<>();
        int lowQualityDropped = 0;
        int duplicatesDropped = 0;
        List<RagChunk> retainedChunks = new ArrayList<>();
        for (RagChunk sourceChunk : request.chunks()) {
            String chunk = sourceChunk == null ? null : sourceChunk.content();
            String cleaned = AiTool.cleanText(RagTextUtils.standardClean(chunk));
            if (cleaned == null || cleaned.isBlank()) {
                continue;
            }
            if (RagTextUtils.isTocLikeChunk(chunk)
                    || RagTextUtils.isLowQualityChunk(cleaned)) {
                lowQualityDropped += 1;
                continue;
            }
            if (!chunkHashes.add(RagTextUtils.sha256(cleaned))) {
                duplicatesDropped += 1;
                continue;
            }
            chunks.add(cleaned);
            retainedChunks.add(new RagChunk(cleaned, sourceChunk.resources()));
            if (chunks.size() >= ragProperties.getMaxChunksPerDocument()) {
                break;
            }
        }
        if (lowQualityDropped > 0 || duplicatesDropped > 0) {
            log.info("[RAG] Chunk 清洗过滤 doc={} lowQuality={} duplicates={} kept={}",
                    request.parentDocId(), lowQualityDropped, duplicatesDropped, chunks.size());
        }
        if (chunks.isEmpty()) {
            return result(false, request, 0, "文本清洗后为空");
        }

        progress.stage(
                RagIngestionTaskStatus.EMBEDDING,
                "正在向量化 " + chunks.size() + " 个内容片段");
        String summary = RagTextUtils.summaryFromChunks(chunks, ragProperties.getSummaryChars());
        Map<String, Float> summarySparse = Map.of();
        if (!summary.isBlank()) {
            try {
                summarySparse = embeddingService.getVectorByText(summary).getSpareEmbeddings();
            } catch (Exception e) {
                log.warn("[RAG] 摘要稀疏向量生成失败 doc={}，继续写入稠密向量: {}",
                        request.parentDocId(), e.getMessage());
            }
        }

        BulkRequest.Builder bulk = new BulkRequest.Builder();
        int validChunks = 0;
        long ingestedAt = System.currentTimeMillis();
        for (int i = 0; i < retainedChunks.size(); i++) {
            RagChunk sourceChunk = retainedChunks.get(i);
            String chunk = sourceChunk.content();
            try {
                Float[] dense = embeddingService.getVectorByText(
                        request.titleBase() + "\n" + chunk).getDenseEmbeddings();
                if (dense == null || dense.length == 0) {
                    continue;
                }

                RagDocument document = new RagDocument();
                document.setId(request.parentDocId() + "_" + i);
                document.setContentDense(dense);
                document.setTitle(request.titleBase());
                document.setContent(chunk);
                document.setSummary(summary);
                document.setSummarySparse(summarySparse);
                document.setParentDocId(request.parentDocId());
                document.setChunkIndex(i);
                document.setChannel(request.channel());
                document.setMediaType(request.mediaType());
                document.setSourceFileName(request.sourceName());
                document.setSourceUrl(request.sourceUrl());
                document.setPageNumber(i);
                document.setDocType(request.docType());
                document.setOwnerUserId(request.ownerUserId());
                document.setOwnerName(request.ownerName());
                document.setVisibility(request.visibility());
                document.setSyncRunId(request.syncRunId());
                document.setIngestedAt(ingestedAt);
                document.setAllowedUserKeys(request.allowedUserKeys());
                document.setAllowedGroupNames(request.allowedGroupNames());
                document.setResources(sourceChunk.resources());
                document.setConfluenceId(request.confluenceId());
                document.setSpaceKey(request.spaceKey());
                document.setSpaceId(request.spaceId());
                document.setSpaceName(request.spaceName());
                document.setVersionNumber(request.versionNumber());
                document.setLastModified(request.lastModified());

                bulk.operations(op -> op.index(ix -> ix
                        .index(rrfProperties.getIndexName())
                        .id(document.getId())
                        .document(document)));
                validChunks++;
            } catch (Exception e) {
                log.warn("[RAG] chunk 向量化失败 doc={} chunk={}: {}",
                        request.parentDocId(), i, e.getMessage());
            }
        }

        if (validChunks == 0) {
            return result(false, request, 0, "所有 chunk 向量化失败");
        }

        progress.stage(
                RagIngestionTaskStatus.INDEXING,
                "正在写入知识库索引 " + validChunks + " 个片段");
        try {
            BulkResponse response = esClient.bulk(bulk.build());
            long errors = response.items().stream()
                    .filter(item -> item.error() != null)
                    .count();
            if (errors > 0) {
                String detail = firstError(response);
                log.warn("[RAG] ES 批量写入部分失败 doc={} total={} errors={} first={}",
                        request.parentDocId(), response.items().size(), errors, detail);
                return result(false, request, validChunks - (int) errors,
                        "ES 写入失败 " + errors + " 条: " + detail);
            }
            cleanupOldChunks(request.parentDocId(), request.syncRunId());
            return result(true, request, validChunks, "入库成功");
        } catch (Exception e) {
            log.error("[RAG] ES 批量写入失败 doc={}", request.parentDocId(), e);
            return result(false, request, 0, "ES 写入失败: " + e.getMessage());
        }
    }

    private void cleanupOldChunks(String parentDocId, String syncRunId) {
        if (syncRunId == null || syncRunId.isBlank()) {
            return;
        }
        try {
            esClient.deleteByQuery(d -> d
                    .index(rrfProperties.getIndexName())
                    .query(q -> q.bool(b -> b
                            .must(m -> m.term(t -> t
                                    .field("parentDocId")
                                    .value(parentDocId)))
                            .mustNot(m -> m.term(t -> t
                                    .field("syncRunId")
                                    .value(syncRunId))))));
        } catch (Exception e) {
            // 新数据已经成功写入；旧 chunk 清理失败不能反向判整次入库失败。
            log.warn("[RAG] 旧 chunk 清理失败 parentDocId={}: {}", parentDocId, e.getMessage());
        }
    }

    private static String firstError(BulkResponse response) {
        for (BulkResponseItem item : response.items()) {
            if (item.error() != null) {
                return item.error().reason();
            }
        }
        return "unknown";
    }

    private static RagIngestionResult result(
            boolean success, RagIndexRequest request, int count, String message) {
        return new RagIngestionResult(
                success,
                request == null ? null : request.parentDocId(),
                request == null ? null : request.sourceName(),
                count,
                message);
    }
}

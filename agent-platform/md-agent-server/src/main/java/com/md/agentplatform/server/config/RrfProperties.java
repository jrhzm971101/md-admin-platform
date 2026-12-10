package com.md.agentplatform.server.config;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.stereotype.Component;

/**
 * RRF 混合检索可调参数。前缀 {@code retrieval}。
 */
@Component
@ConfigurationProperties(prefix = "retrieval")
public class RrfProperties {

    private String indexName = "doc_vector";
    private int rrfWindow = 50;
    private int rrfK = 60;
    private int topN = 20;
    private int knnCandidates = 500;
    private int knnK = 20;
    /** 同一父文档最多返回的 chunk 数，避免摘要稀疏向量造成单文档霸榜。 */
    private int maxChunksPerDocument = 2;
    /**
     * 兼容早期没有 allowedUserKeys 字段的数据。
     * 全量重建索引并确认所有文档写入权限字段后，应关闭此项。
     */
    private boolean legacyDocumentsPublic = true;

    public String getIndexName() { return indexName; }
    public void setIndexName(String indexName) { this.indexName = indexName; }

    public int getRrfWindow() { return rrfWindow; }
    public void setRrfWindow(int rrfWindow) { this.rrfWindow = rrfWindow; }

    public int getRrfK() { return rrfK; }
    public void setRrfK(int rrfK) { this.rrfK = rrfK; }

    public int getTopN() { return topN; }
    public void setTopN(int topN) { this.topN = topN; }

    public int getKnnCandidates() { return knnCandidates; }
    public void setKnnCandidates(int knnCandidates) { this.knnCandidates = knnCandidates; }

    public int getKnnK() { return knnK; }
    public void setKnnK(int knnK) { this.knnK = knnK; }

    public int getMaxChunksPerDocument() { return maxChunksPerDocument; }
    public void setMaxChunksPerDocument(int maxChunksPerDocument) {
        this.maxChunksPerDocument = Math.max(1, maxChunksPerDocument);
    }

    public boolean isLegacyDocumentsPublic() { return legacyDocumentsPublic; }
    public void setLegacyDocumentsPublic(boolean legacyDocumentsPublic) {
        this.legacyDocumentsPublic = legacyDocumentsPublic;
    }
}

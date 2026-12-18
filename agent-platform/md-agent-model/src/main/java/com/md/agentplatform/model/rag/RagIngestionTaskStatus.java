package com.md.agentplatform.model.rag;

/**
 * 文档异步入库状态机。
 *
 * <p>正常主链：QUEUED → PARSING → ANALYZING_MEDIA → EMBEDDING → INDEXING → SUCCEEDED。
 * 纯文本文档会跳过 ANALYZING_MEDIA；任意非终态失败后进入 FAILED。
 */
public enum RagIngestionTaskStatus {
    QUEUED,
    PARSING,
    ANALYZING_MEDIA,
    EMBEDDING,
    INDEXING,
    SUCCEEDED,
    FAILED;

    public boolean terminal() {
        return this == SUCCEEDED || this == FAILED;
    }
}

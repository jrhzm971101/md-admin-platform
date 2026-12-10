package com.md.agentplatform.model.rag.request;

/**
 * Wiki 同步请求。full=true 时忽略增量时间戳并重建 Wiki 索引。
 */
public record RagWikiSyncRequest(Boolean full) {
}

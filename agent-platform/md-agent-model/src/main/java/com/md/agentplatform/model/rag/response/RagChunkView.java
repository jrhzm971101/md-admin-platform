package com.md.agentplatform.model.rag.response;

/**
 * 文档详情抽屉中的 chunk 预览。
 */
public record RagChunkView(
        String chunkId,
        Integer chunkIndex,
        String title,
        String content) {
}

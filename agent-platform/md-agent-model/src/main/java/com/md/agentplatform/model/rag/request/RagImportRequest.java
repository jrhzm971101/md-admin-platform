package com.md.agentplatform.model.rag.request;

/**
 * 从 URL 或服务端可访问路径导入文档。
 */
public record RagImportRequest(String location) {
}

package com.md.agentplatform.model.rag.request;

/**
 * RAG 页面检索请求。
 */
public record RagSearchRequest(String query, Integer limit) {
}

package com.md.agentplatform.server.service;

import com.md.agentplatform.model.rag.response.RagSearchHit;

import java.util.List;

public interface IntelligentRetrievalService {

    /**
     * 检索当前用户可见的知识库文档。
     *
     * @param query  自然语言问题
     * @param userId 可信用户身份，必须来自 RuntimeContext 或 JWT
     * @param limit  返回 chunk 上限
     */
    List<RagSearchHit> search(String query, String userId, int limit);
}

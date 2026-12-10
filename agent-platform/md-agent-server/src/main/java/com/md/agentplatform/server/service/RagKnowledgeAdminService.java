package com.md.agentplatform.server.service;

import com.md.agentplatform.model.common.response.PageResult;
import com.md.agentplatform.model.rag.response.RagChunkView;
import com.md.agentplatform.model.rag.response.RagDocumentView;
import com.md.agentplatform.model.rag.response.RagModuleStatsView;

import java.util.List;

/**
 * RAG 页面所需的文档管理能力。
 */
public interface RagKnowledgeAdminService {

    PageResult<RagDocumentView> listDocuments(
            String keyword,
            String docType,
            String userId,
            boolean includeAll,
            int page,
            int size);

    RagDocumentView document(String parentDocId, String userId, boolean includeAll);

    List<RagChunkView> chunks(String parentDocId, String userId, boolean includeAll);

    void deleteDocument(String parentDocId, String userId, boolean includeAll);

    RagModuleStatsView stats(String userId, boolean includeAll);
}

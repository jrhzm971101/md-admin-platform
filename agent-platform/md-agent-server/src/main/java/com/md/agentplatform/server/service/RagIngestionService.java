package com.md.agentplatform.server.service;

import com.md.agentplatform.model.rag.RagIngestionResult;

import java.nio.file.Path;

/**
 * 文档解析、切片和向量入库服务。
 */
public interface RagIngestionService {

    RagIngestionResult ingestLocation(String location, String userId, String ownerName);

    RagIngestionResult ingestPath(
            Path path, String fileName, String userId, String ownerName);
}

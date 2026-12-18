package com.md.agentplatform.server.service;

import com.md.agentplatform.model.rag.RagIngestionResult;
import com.md.agentplatform.server.rag.RagIngestionProgress;

import java.nio.file.Path;

/**
 * 文档解析、切片和向量入库服务。
 */
public interface RagIngestionService {

    default RagIngestionResult ingestLocation(String location, String userId, String ownerName) {
        return ingestLocation(
                location, userId, ownerName, RagIngestionProgress.NOOP);
    }

    RagIngestionResult ingestLocation(
            String location,
            String userId,
            String ownerName,
            RagIngestionProgress progress);

    default RagIngestionResult ingestPath(
            Path path, String fileName, String userId, String ownerName) {
        return ingestPath(
                path, fileName, userId, ownerName, RagIngestionProgress.NOOP);
    }

    RagIngestionResult ingestPath(
            Path path,
            String fileName,
            String userId,
            String ownerName,
            RagIngestionProgress progress);
}

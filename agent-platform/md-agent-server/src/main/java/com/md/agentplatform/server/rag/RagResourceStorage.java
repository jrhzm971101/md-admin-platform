package com.md.agentplatform.server.rag;

import java.nio.file.Path;

/**
 * RAG 原文件和派生资源对象存储边界。
 */
public interface RagResourceStorage {

    StoredResource put(Path path, String key, String mimeType, String fileName);

    StoredResource put(byte[] bytes, String key, String mimeType, String fileName);

    String presignedUrl(String key, long ttlSeconds);

    void delete(String key);

    String bucket();

    record StoredResource(String bucket, String key, String uri) {
    }
}

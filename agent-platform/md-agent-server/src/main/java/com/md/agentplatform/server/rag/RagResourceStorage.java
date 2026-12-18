package com.md.agentplatform.server.rag;

import java.nio.file.Path;

/**
 * RAG 原文件和派生资源对象存储边界。
 */
public interface RagResourceStorage {

    StoredResource put(Path path, String key, String mimeType, String fileName);

    StoredResource put(byte[] bytes, String key, String mimeType, String fileName);

    String presignedUrl(String key, long ttlSeconds);

    /** 下载暂存对象到任务执行目录；用于异步上传任务跨请求继续读取原文件。 */
    void download(String key, Path target);

    void delete(String key);

    String bucket();

    record StoredResource(String bucket, String key, String uri) {
    }
}

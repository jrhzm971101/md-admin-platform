package com.md.agentplatform.server.artifact;

import java.io.InputStream;

/** Artifact 对象存储边界。正文只进私有对象存储，不写 MySQL 或对话消息。 */
interface ArtifactObjectStore {

    StoredObject put(String key, byte[] content, String mimeType, String sha256, String fileName);

    /**
     * 生成对象存储的临时读取直链；不支持时返回 null，由调用方回落到平台代理下载。
     */
    String presignedDownloadUrl(String key, long ttlSeconds);

    InputStream open(String key);

    void delete(String key);

    record StoredObject(String versionId, String etag) {
    }
}

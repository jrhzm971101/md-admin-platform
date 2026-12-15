package com.md.agentplatform.server.artifact;

import java.io.InputStream;

/** Artifact 对象存储边界。正文只进私有对象存储，不写 MySQL 或对话消息。 */
interface ArtifactObjectStore {

    StoredObject put(String key, byte[] content, String mimeType, String sha256);

    InputStream open(String key);

    void delete(String key);

    record StoredObject(String versionId, String etag) {
    }
}

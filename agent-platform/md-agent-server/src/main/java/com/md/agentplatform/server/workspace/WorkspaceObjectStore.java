package com.md.agentplatform.server.workspace;

/** 配置文件对象存储抽象；测试可替换为内存实现。 */
public interface WorkspaceObjectStore {

    record StoredObject(String etag, String versionId) {
    }

    StoredObject put(String key, byte[] content, String contentType, String sha256);

    byte[] get(String key);

    boolean exists(String key);
}

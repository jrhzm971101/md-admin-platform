package com.md.agentplatform.server.chat;

/** 用户对话附件正文的对象存储边界。数据库只保存选择、展示和授权所需的元数据。 */
interface ChatAttachmentObjectStore {

    String bucket();

    void put(String key, byte[] content, String mimeType, String sha256, String fileName);

    String presignedDownloadUrl(String key, long ttlSeconds);

    void delete(String key);
}

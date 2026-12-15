package com.md.agentplatform.model.chat.response;

/**
 * 对话产物对客户端的公开视图。
 *
 * <p>对象存储的 bucket/key 和内部归属字段不出现在这里。下载地址只指向本平台的
 * 鉴权代理接口；Artifact ID 本身不是访问凭据。
 */
public record ChatArtifactView(
        String artifactId,
        String turnId,
        String fileName,
        String mimeType,
        long sizeBytes,
        String sha256,
        String status,
        String downloadUrl,
        Long expiresAtMs) {
}

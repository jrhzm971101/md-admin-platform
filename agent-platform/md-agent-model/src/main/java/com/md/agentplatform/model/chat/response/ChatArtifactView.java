package com.md.agentplatform.model.chat.response;

/**
 * 对话产物对客户端的公开视图。
 *
 * <p>对象存储的 bucket/key 和内部归属字段不出现在这里。downloadUrl 优先返回对象存储短期
 * 预签名直链（页面直连下载，不经应用 Pod 代理大文件流）；预签名不可用时回落本平台鉴权代理。
 * Artifact ID 本身不是访问凭据。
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

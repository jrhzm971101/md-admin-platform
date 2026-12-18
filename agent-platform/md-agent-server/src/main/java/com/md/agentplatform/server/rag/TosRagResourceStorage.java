package com.md.agentplatform.server.rag;

import com.md.agentplatform.server.artifact.ArtifactException;
import com.volcengine.tos.TOSV2;
import com.volcengine.tos.model.object.DeleteObjectInput;
import com.volcengine.tos.model.object.GetObjectV2Input;
import com.volcengine.tos.model.object.GetObjectV2Output;
import com.volcengine.tos.model.object.ObjectMetaRequestOptions;
import com.volcengine.tos.model.object.PreSignedURLInput;
import com.volcengine.tos.model.object.PreSignedURLOutput;
import com.volcengine.tos.model.object.PutObjectInput;

import java.io.ByteArrayInputStream;
import java.io.InputStream;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;

/**
 * RAG 资源在 TOS 中的不可变对象实现。
 */
public final class TosRagResourceStorage implements RagResourceStorage {

    private final TOSV2 client;
    private final String bucket;

    public TosRagResourceStorage(TOSV2 client, String bucket) {
        if (client == null || bucket == null || bucket.isBlank()) {
            throw new IllegalArgumentException("RAG 资源存储缺少 TOS client 或 bucket");
        }
        this.client = client;
        this.bucket = bucket.trim();
    }

    @Override
    public StoredResource put(Path path, String key, String mimeType, String fileName) {
        try (InputStream stream = Files.newInputStream(path)) {
            return put(stream, Files.size(path), key, mimeType, fileName);
        } catch (Exception e) {
            throw unavailable("RAG 原文件保存失败", e);
        }
    }

    @Override
    public StoredResource put(byte[] bytes, String key, String mimeType, String fileName) {
        try {
            return put(new ByteArrayInputStream(bytes), bytes.length, key, mimeType, fileName);
        } catch (Exception e) {
            throw unavailable("RAG 资源保存失败", e);
        }
    }

    private StoredResource put(
            InputStream stream,
            long length,
            String key,
            String mimeType,
            String fileName) {
        ObjectMetaRequestOptions metadata = new ObjectMetaRequestOptions()
                .setContentType(mimeType)
                .setCustomMetadata(Map.of("ragAsset", "true"));
        if (fileName != null && !fileName.isBlank()) {
            String encoded = URLEncoder.encode(fileName, StandardCharsets.UTF_8)
                    .replace("+", "%20");
            metadata.setContentDisposition(
                    "inline; filename*=UTF-8''" + encoded);
        }
        client.putObject(new PutObjectInput()
                .setBucket(bucket)
                .setKey(key)
                .setContent(stream)
                .setContentLength(length)
                .setOptions(metadata));
        return new StoredResource(bucket, key, "tos://" + bucket + "/" + key);
    }

    @Override
    public String presignedUrl(String key, long ttlSeconds) {
        if (key == null || key.isBlank()) {
            return null;
        }
        try {
            long expires = Math.max(60L, Math.min(ttlSeconds, 7L * 24 * 3600));
            PreSignedURLOutput output = client.preSignedURL(new PreSignedURLInput()
                    .setHttpMethod("GET")
                    .setBucket(bucket)
                    .setKey(key)
                    .setExpires(expires));
            return output == null ? null : output.getSignedUrl();
        } catch (Exception e) {
            throw unavailable("RAG 资源预览地址生成失败", e);
        }
    }

    @Override
    public void download(String key, Path target) {
        try {
            Files.createDirectories(target.getParent());
            try (GetObjectV2Output output = client.getObject(new GetObjectV2Input()
                    .setBucket(bucket)
                    .setKey(key))) {
                Files.copy(output.getContent(), target,
                        java.nio.file.StandardCopyOption.REPLACE_EXISTING);
            }
        } catch (Exception e) {
            throw unavailable("RAG 暂存文件读取失败", e);
        }
    }

    @Override
    public void delete(String key) {
        if (key == null || key.isBlank()) {
            return;
        }
        try {
            client.deleteObject(new DeleteObjectInput().setBucket(bucket).setKey(key));
        } catch (Exception e) {
            throw unavailable("RAG 资源清理失败", e);
        }
    }

    @Override
    public String bucket() {
        return bucket;
    }

    private static ArtifactException unavailable(String message, Exception cause) {
        return new ArtifactException(ArtifactException.Kind.UNAVAILABLE, message, cause);
    }
}

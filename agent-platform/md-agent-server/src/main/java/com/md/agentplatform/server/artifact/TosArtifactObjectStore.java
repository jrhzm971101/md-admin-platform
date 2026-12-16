package com.md.agentplatform.server.artifact;

import com.volcengine.tos.TOSV2;
import com.volcengine.tos.model.object.DeleteObjectInput;
import com.volcengine.tos.model.object.GetObjectV2Input;
import com.volcengine.tos.model.object.GetObjectV2Output;
import com.volcengine.tos.model.object.HeadObjectV2Input;
import com.volcengine.tos.model.object.HeadObjectV2Output;
import com.volcengine.tos.model.object.ObjectMetaRequestOptions;
import com.volcengine.tos.model.object.PutObjectInput;
import com.volcengine.tos.model.object.PutObjectOutput;
import com.volcengine.tos.model.object.PreSignedURLInput;
import com.volcengine.tos.model.object.PreSignedURLOutput;

import java.io.ByteArrayInputStream;
import java.io.FilterInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.util.Map;

/** TOS 中的不可变 Artifact 对象。 */
final class TosArtifactObjectStore implements ArtifactObjectStore {

    private final TOSV2 client;
    private final String bucket;

    TosArtifactObjectStore(TOSV2 client, String bucket) {
        if (client == null || bucket == null || bucket.isBlank()) {
            throw new IllegalArgumentException("Artifact TOS client/bucket 不能为空");
        }
        this.client = client;
        this.bucket = bucket.trim();
    }

    @Override
    public StoredObject put(String key, byte[] content, String mimeType, String sha256, String fileName) {
        try {
            ObjectMetaRequestOptions metadata = new ObjectMetaRequestOptions()
                    .setContentType(mimeType)
                    .setCustomMetadata(Map.of("sha256", sha256));
            if (fileName != null && !fileName.isBlank()) {
                metadata.setContentDisposition(contentDisposition(fileName));
            }
            PutObjectOutput output = client.putObject(new PutObjectInput()
                    .setBucket(bucket)
                    .setKey(key)
                    .setContent(new ByteArrayInputStream(content))
                    .setContentLength(content.length)
                    .setOptions(metadata));
            HeadObjectV2Output head = client.headObject(new HeadObjectV2Input()
                    .setBucket(bucket)
                    .setKey(key));
            if (head.getContentLength() != content.length) {
                delete(key);
                throw new IllegalStateException("TOS 对象大小校验失败");
            }
            return new StoredObject(output.getVersionID(), output.getEtag());
        } catch (ArtifactException e) {
            throw e;
        } catch (Exception e) {
            throw new ArtifactException(
                    ArtifactException.Kind.UNAVAILABLE,
                    "文件保存服务暂时不可用，请稍后重试",
                    e);
        }
    }

    @Override
    public String presignedDownloadUrl(String key, long ttlSeconds) {
        try {
            long expires = Math.max(60L, Math.min(ttlSeconds, 7L * 24 * 3600));
            PreSignedURLOutput output = client.preSignedURL(new PreSignedURLInput()
                    .setHttpMethod("GET")
                    .setBucket(bucket)
                    .setKey(key)
                    .setExpires(expires));
            return output == null ? null : output.getSignedUrl();
        } catch (Exception e) {
            throw new ArtifactException(
                    ArtifactException.Kind.UNAVAILABLE,
                    "生成文件下载链接失败，请稍后重试",
                    e);
        }
    }

    @Override
    public InputStream open(String key) {
        try {
            GetObjectV2Output output = client.getObject(new GetObjectV2Input()
                    .setBucket(bucket)
                    .setKey(key));
            return new FilterInputStream(output.getContent()) {
                @Override
                public void close() throws IOException {
                    try {
                        super.close();
                    } finally {
                        output.close();
                    }
                }
            };
        } catch (Exception e) {
            throw new ArtifactException(
                    ArtifactException.Kind.UNAVAILABLE,
                    "文件暂时无法读取，请稍后重试",
                    e);
        }
    }

    @Override
    public void delete(String key) {
        try {
            client.deleteObject(new DeleteObjectInput().setBucket(bucket).setKey(key));
        } catch (Exception e) {
            throw new ArtifactException(
                    ArtifactException.Kind.UNAVAILABLE,
                    "文件清理暂时失败，稍后重试",
                    e);
        }
    }

    private static String contentDisposition(String fileName) {
        String normalized = java.text.Normalizer.normalize(fileName, java.text.Normalizer.Form.NFC);
        String encoded = URLEncoder.encode(normalized, StandardCharsets.UTF_8).replace("+", "%20");
        String fallback = encoded.replace("%", "_").replaceAll("[_]+", "_");
        return "attachment; filename=\"" + fallback + "\"; filename*=UTF-8''" + encoded;
    }
}

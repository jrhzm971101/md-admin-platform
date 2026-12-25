package com.md.agentplatform.server.chat;

import com.volcengine.tos.TOSV2;
import com.volcengine.tos.model.object.DeleteObjectInput;
import com.volcengine.tos.model.object.HeadObjectV2Input;
import com.volcengine.tos.model.object.HeadObjectV2Output;
import com.volcengine.tos.model.object.ObjectMetaRequestOptions;
import com.volcengine.tos.model.object.PreSignedURLInput;
import com.volcengine.tos.model.object.PreSignedURLOutput;
import com.volcengine.tos.model.object.PutObjectInput;

import java.io.ByteArrayInputStream;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.util.Map;

/** 用户图片/文档的不可变 TOS 对象；读取时按历史接口要求临时签发 URL。 */
final class TosChatAttachmentObjectStore implements ChatAttachmentObjectStore {

    private final TOSV2 client;
    private final String bucket;

    TosChatAttachmentObjectStore(TOSV2 client, String bucket) {
        if (client == null || bucket == null || bucket.isBlank()) {
            throw new IllegalArgumentException("Chat attachment TOS client/bucket 不能为空");
        }
        this.client = client;
        this.bucket = bucket.trim();
    }

    @Override
    public String bucket() {
        return bucket;
    }

    @Override
    public void put(String key, byte[] content, String mimeType, String sha256, String fileName) {
        try {
            ObjectMetaRequestOptions metadata = new ObjectMetaRequestOptions()
                    .setContentType(mimeType)
                    .setCustomMetadata(Map.of("sha256", sha256))
                    .setContentDisposition(contentDisposition(fileName));
            client.putObject(new PutObjectInput()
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
                throw new IllegalStateException("TOS 附件大小校验失败");
            }
        } catch (RuntimeException error) {
            throw error;
        } catch (Exception error) {
            throw new IllegalStateException("保存用户附件失败: " + error.getMessage(), error);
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
        } catch (Exception error) {
            throw new IllegalStateException("生成附件读取链接失败: " + error.getMessage(), error);
        }
    }

    @Override
    public void delete(String key) {
        try {
            client.deleteObject(new DeleteObjectInput().setBucket(bucket).setKey(key));
        } catch (Exception ignored) {
            // 清理失败只留下未引用对象，不反向影响已经失败的上传流程。
        }
    }

    private static String contentDisposition(String fileName) {
        String normalized = java.text.Normalizer.normalize(fileName, java.text.Normalizer.Form.NFC);
        String encoded = URLEncoder.encode(normalized, StandardCharsets.UTF_8).replace("+", "%20");
        String fallback = encoded.replace("%", "_").replaceAll("[_]+", "_");
        return "attachment; filename=\"" + fallback + "\"; filename*=UTF-8''" + encoded;
    }
}

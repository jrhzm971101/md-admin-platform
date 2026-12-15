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

import java.io.ByteArrayInputStream;
import java.io.FilterInputStream;
import java.io.IOException;
import java.io.InputStream;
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
    public StoredObject put(String key, byte[] content, String mimeType, String sha256) {
        try {
            PutObjectOutput output = client.putObject(new PutObjectInput()
                    .setBucket(bucket)
                    .setKey(key)
                    .setContent(new ByteArrayInputStream(content))
                    .setContentLength(content.length)
                    .setOptions(new ObjectMetaRequestOptions()
                            .setContentType(mimeType)
                            .setCustomMetadata(Map.of("sha256", sha256))));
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
}

package com.md.agentplatform.server.workspace;

import com.volcengine.tos.TOSV2;
import com.volcengine.tos.model.object.GetObjectV2Input;
import com.volcengine.tos.model.object.GetObjectV2Output;
import com.volcengine.tos.model.object.HeadObjectV2Input;
import com.volcengine.tos.model.object.PutObjectInput;
import com.volcengine.tos.model.object.PutObjectOutput;
import com.volcengine.tos.model.object.ObjectMetaRequestOptions;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.util.Map;

/** TOS 配置对象存储。只保存不可变 revision 对象，当前指针在 MySQL。 */
public final class TosWorkspaceObjectStore implements WorkspaceObjectStore {

    private final TOSV2 client;
    private final String bucket;

    public TosWorkspaceObjectStore(TOSV2 client, String bucket) {
        this.client = client;
        this.bucket = requireText(bucket, "TOS bucket");
    }

    @Override
    public StoredObject put(String key, byte[] content, String contentType, String sha256) {
        try {
            PutObjectOutput output = client.putObject(new PutObjectInput()
                    .setBucket(bucket)
                    .setKey(key)
                    .setContent(new ByteArrayInputStream(content))
                    .setContentLength(content.length)
                    .setOptions(new ObjectMetaRequestOptions()
                            .setContentType(contentType == null ? "application/octet-stream" : contentType)
                            .setCustomMetadata(Map.of("sha256", sha256))));
            return new StoredObject(output.getEtag(), output.getVersionID());
        } catch (Exception e) {
            throw new WorkspaceConfigException(
                    WorkspaceConfigException.Kind.UNAVAILABLE, "写入 TOS 配置对象失败: " + key, e);
        }
    }

    @Override
    public byte[] get(String key) {
        try (GetObjectV2Output output = client.getObject(new GetObjectV2Input()
                .setBucket(bucket)
                .setKey(key))) {
            ByteArrayOutputStream buffer = new ByteArrayOutputStream();
            output.getContent().transferTo(buffer);
            return buffer.toByteArray();
        } catch (Exception e) {
            throw new WorkspaceConfigException(
                    WorkspaceConfigException.Kind.NOT_FOUND, "读取 TOS 配置对象失败: " + key, e);
        }
    }

    @Override
    public boolean exists(String key) {
        try {
            client.headObject(new HeadObjectV2Input().setBucket(bucket).setKey(key));
            return true;
        } catch (Exception e) {
            return false;
        }
    }

    private static String requireText(String value, String name) {
        if (value == null || value.isBlank()) {
            throw new IllegalArgumentException(name + " must not be blank");
        }
        return value.trim();
    }
}

package com.md.agentplatform.server.sandbox;

import com.volcengine.tos.TOSV2;
import com.volcengine.tos.TOSV2ClientBuilder;
import com.volcengine.tos.model.object.DeleteObjectInput;
import org.apache.commons.compress.archivers.tar.TarArchiveEntry;
import org.apache.commons.compress.archivers.tar.TarArchiveInputStream;
import org.apache.commons.compress.archivers.tar.TarArchiveOutputStream;
import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.Test;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

class TosRemoteSnapshotClientLiveTest {

    @Test
    void uploadExistsDownloadAndCleanup() throws Exception {
        String bucket = System.getenv("TOS_BUCKET");
        String accessKey = System.getenv("TOS_ACCESS_KEY");
        String secretKey = System.getenv("TOS_SECRET_KEY");
        Assumptions.assumeTrue(notBlank(bucket), "TOS_BUCKET is not configured");
        Assumptions.assumeTrue(notBlank(accessKey), "TOS_ACCESS_KEY is not configured");
        Assumptions.assumeTrue(notBlank(secretKey), "TOS_SECRET_KEY is not configured");

        String region = envOrDefault("TOS_REGION", "cn-beijing");
        String endpoint = envOrDefault("TOS_ENDPOINT", "tos-cn-beijing.volces.com");
        String prefix = envOrDefault(
                "TOS_TEST_PREFIX", "md-agent-platform/sandbox-snapshots/live-test");
        String snapshotId = "live-" + UUID.randomUUID();
        byte[] payload = tarWithMarker("tos-live-download");

        TOSV2 tos = new TOSV2ClientBuilder().build(region, endpoint, accessKey, secretKey);
        TosRemoteSnapshotClient client = new TosRemoteSnapshotClient(tos, bucket, prefix);
        try {
            client.upload(snapshotId, new ByteArrayInputStream(payload));
            assertThat(client.exists(snapshotId)).isTrue();
            try (InputStream downloaded = client.download(snapshotId)) {
                assertThat(readMarker(downloaded)).isEqualTo("tos-live-download");
            }
        } finally {
            tos.deleteObject(new DeleteObjectInput()
                    .setBucket(bucket)
                    .setKey(client.objectKey(snapshotId)));
        }
    }

    private static String envOrDefault(String name, String defaultValue) {
        String value = System.getenv(name);
        return value == null || value.isBlank() ? defaultValue : value.trim();
    }

    private static boolean notBlank(String value) {
        return value != null && !value.isBlank();
    }

    private static byte[] tarWithMarker(String marker) throws Exception {
        ByteArrayOutputStream output = new ByteArrayOutputStream();
        try (TarArchiveOutputStream tar = new TarArchiveOutputStream(output)) {
            byte[] content = marker.getBytes(StandardCharsets.UTF_8);
            TarArchiveEntry entry = new TarArchiveEntry("./marker.txt");
            entry.setSize(content.length);
            tar.putArchiveEntry(entry);
            tar.write(content);
            tar.closeArchiveEntry();
            tar.finish();
        }
        return output.toByteArray();
    }

    private static String readMarker(InputStream input) throws Exception {
        try (TarArchiveInputStream tar = new TarArchiveInputStream(input)) {
            TarArchiveEntry entry;
            while ((entry = tar.getNextTarEntry()) != null) {
                if (entry.getName().endsWith("marker.txt")) {
                    return new String(tar.readAllBytes(), StandardCharsets.UTF_8);
                }
            }
        }
        throw new IllegalStateException("marker.txt not found in downloaded tar");
    }
}

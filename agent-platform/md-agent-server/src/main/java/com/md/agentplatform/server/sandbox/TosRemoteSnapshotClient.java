package com.md.agentplatform.server.sandbox;

import com.volcengine.tos.TOSV2;
import com.volcengine.tos.model.object.DoesObjectExistInput;
import com.volcengine.tos.model.object.GetObjectV2Input;
import com.volcengine.tos.model.object.GetObjectV2Output;
import com.volcengine.tos.model.object.PutObjectInput;
import io.agentscope.harness.agent.sandbox.snapshot.RemoteSnapshotClient;
import org.apache.commons.compress.archivers.tar.TarArchiveEntry;
import org.apache.commons.compress.archivers.tar.TarArchiveInputStream;
import org.apache.commons.compress.archivers.tar.TarArchiveOutputStream;
import org.apache.commons.compress.utils.IOUtils;

import java.io.FilterInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.FileSystems;
import java.nio.file.PathMatcher;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.List;

/**
 * TOS 快照存储。
 */
public final class TosRemoteSnapshotClient implements RemoteSnapshotClient {

    private final TOSV2 tosClient;
    private final String bucket;
    private final String prefix;
    private final List<String> excludePaths;

    public TosRemoteSnapshotClient(TOSV2 tosClient, String bucket, String prefix) {
        this(tosClient, bucket, prefix, List.of());
    }

    public TosRemoteSnapshotClient(
            TOSV2 tosClient, String bucket, String prefix, List<String> excludePaths) {
        this.tosClient = tosClient;
        this.bucket = requireText(bucket, "TOS bucket");
        this.prefix = normalizePrefix(prefix);
        this.excludePaths = normalizeExcludePaths(excludePaths);
    }

    @Override
    public void upload(String snapshotId, InputStream data) throws Exception {
        Path temp = Files.createTempFile("agent-sandbox-snapshot-", ".tar");
        try (InputStream input = data;
             OutputStream output = Files.newOutputStream(temp)) {
            normalizeSnapshotArchive(input, output, excludePaths);
            try (InputStream upload = Files.newInputStream(temp)) {
                tosClient.putObject(new PutObjectInput()
                        .setBucket(bucket)
                        .setKey(objectKey(snapshotId))
                        .setContent(upload)
                        .setContentLength(Files.size(temp)));
            }
        } finally {
            Files.deleteIfExists(temp);
        }
    }

    @Override
    public InputStream download(String snapshotId) throws Exception {
        GetObjectV2Output output = tosClient.getObject(new GetObjectV2Input()
                .setBucket(bucket)
                .setKey(objectKey(snapshotId)));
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
    }

    @Override
    public boolean exists(String snapshotId) {
        return tosClient.doesObjectExist(new DoesObjectExistInput()
                .setBucket(bucket)
                .setKey(objectKey(snapshotId)));
    }

    String objectKey(String snapshotId) {
        String safeId = snapshotId == null ? "" : snapshotId.trim();
        if (!safeId.matches("[A-Za-z0-9._-]{1,180}")) {
            safeId = sha256(safeId);
        }
        return prefix + safeId + ".tar";
    }

    static void normalizeSnapshotArchive(InputStream input, OutputStream output) throws IOException {
        normalizeSnapshotArchive(input, output, List.of());
    }

    static void normalizeSnapshotArchive(
            InputStream input, OutputStream output, List<String> configuredExcludePaths)
            throws IOException {
        try (TarArchiveInputStream tarIn = new TarArchiveInputStream(input);
             TarArchiveOutputStream tarOut = new TarArchiveOutputStream(output)) {
            tarOut.setLongFileMode(TarArchiveOutputStream.LONGFILE_POSIX);
            TarArchiveEntry entry;
            while ((entry = tarIn.getNextTarEntry()) != null) {
                String name = entry.getName();
                if (".".equals(name) || "./".equals(name) || "/".equals(name)) {
                    continue;
                }
                if (isManagedConfigEntry(name)
                        || matchesExcludePath(name, configuredExcludePaths)) {
                    continue;
                }
                tarOut.putArchiveEntry(entry);
                if (!entry.isDirectory()) {
                    IOUtils.copy(tarIn, tarOut);
                }
                tarOut.closeArchiveEntry();
            }
            tarOut.finish();
        }
    }

    /**
     * 可维护配置由 TOS 配置仓库单独管理，不能进入会话快照。
     *
     * <p>否则 Sandbox 停止时会把启动时加载的旧 AGENTS.md 写回快照，下一次恢复时再被配置
     * revision 覆盖，形成不必要的双写；更糟的是恢复失败时会短暂使用旧配置。
     */
    static boolean isManagedConfigEntry(String rawName) {
        String name = rawName == null ? "" : rawName.replace('\\', '/');
        while (name.startsWith("./")) {
            name = name.substring(2);
        }
        while (name.startsWith("/")) {
            name = name.substring(1);
        }
        return name.equals("AGENTS.md")
                || name.equals("tools.json")
                || name.equals(".workspace-config-revision")
                || name.startsWith("subagents/")
                || name.startsWith("knowledge/");
    }

    static boolean matchesExcludePath(String rawName, List<String> excludePaths) {
        String name = normalizeArchiveName(rawName);
        if (name.isEmpty()) {
            return false;
        }
        for (String configured : normalizeExcludePaths(excludePaths)) {
            if (configured.endsWith("/")) {
                String directory = configured.substring(0, configured.length() - 1);
                if (name.equals(directory) || name.startsWith(directory + "/")) {
                    return true;
                }
                // 构建缓存通常位于 code/<repo>/<module>/target，而不是工作区根。
                // 目录规则按路径段匹配任意层级，避免 root-only 规则导致快照膨胀。
                for (String segment : name.split("/")) {
                    if (segment.equals(directory)) {
                        return true;
                    }
                }
                continue;
            }
            PathMatcher matcher = FileSystems.getDefault().getPathMatcher("glob:" + configured);
            if (matcher.matches(Path.of(name))) {
                return true;
            }
        }
        return false;
    }

    private static List<String> normalizeExcludePaths(List<String> values) {
        if (values == null || values.isEmpty()) {
            return List.of();
        }
        List<String> normalized = new ArrayList<>();
        for (String value : values) {
            String pattern = normalizeArchiveName(value);
            if (!pattern.isEmpty()) {
                normalized.add(pattern);
            }
        }
        return List.copyOf(normalized);
    }

    private static String normalizeArchiveName(String rawName) {
        String name = rawName == null ? "" : rawName.replace('\\', '/');
        while (name.startsWith("./")) {
            name = name.substring(2);
        }
        while (name.startsWith("/")) {
            name = name.substring(1);
        }
        return name;
    }

    private static String normalizePrefix(String value) {
        String normalized = value == null ? "" : value.trim();
        while (normalized.startsWith("/")) {
            normalized = normalized.substring(1);
        }
        if (!normalized.isEmpty() && !normalized.endsWith("/")) {
            normalized += "/";
        }
        return normalized;
    }

    private static String requireText(String value, String name) {
        if (value == null || value.isBlank()) {
            throw new IllegalArgumentException(name + " must not be blank");
        }
        return value.trim();
    }

    private static String sha256(String value) {
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            return HexFormat.of().formatHex(digest.digest(value.getBytes(StandardCharsets.UTF_8)));
        } catch (Exception e) {
            throw new IllegalStateException("Cannot hash snapshot id", e);
        }
    }
}

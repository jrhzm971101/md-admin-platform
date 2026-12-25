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

import java.io.FilterOutputStream;
import java.io.FilterInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.io.PipedInputStream;
import java.io.PipedOutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.FileSystems;
import java.nio.file.PathMatcher;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.List;
import java.util.Objects;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Supplier;

/**
 * TOS 快照存储。
 */
public final class TosRemoteSnapshotClient implements RemoteSnapshotClient {

    private final TOSV2 tosClient;
    private final String bucket;
    private final String prefix;
    private final Supplier<SnapshotFilterPolicy.Policy> policySupplier;

    public TosRemoteSnapshotClient(TOSV2 tosClient, String bucket, String prefix) {
        this(tosClient, bucket, prefix, () -> SnapshotFilterPolicy.Policy.unrestricted());
    }

    public TosRemoteSnapshotClient(
            TOSV2 tosClient, String bucket, String prefix, List<String> excludePaths) {
        this(tosClient, bucket, prefix, () -> new SnapshotFilterPolicy.Policy(
                List.of(), excludePaths == null ? List.of() : List.copyOf(excludePaths), 0L));
    }

    public TosRemoteSnapshotClient(
            TOSV2 tosClient, String bucket, String prefix, SnapshotFilterPolicy policyProvider) {
        this(tosClient, bucket, prefix, Objects.requireNonNull(policyProvider, "policyProvider")::current);
    }

    TosRemoteSnapshotClient(
            TOSV2 tosClient, String bucket, String prefix,
            Supplier<SnapshotFilterPolicy.Policy> policySupplier) {
        this.tosClient = tosClient;
        this.bucket = requireText(bucket, "TOS bucket");
        this.prefix = normalizePrefix(prefix);
        this.policySupplier = Objects.requireNonNull(policySupplier, "policySupplier");
    }

    @Override
    public void upload(String snapshotId, InputStream data) throws Exception {
        Path temp = Files.createTempFile("agent-sandbox-snapshot-", ".tar");
        try (InputStream input = data;
             OutputStream output = Files.newOutputStream(temp)) {
            normalizeSnapshotArchive(input, output, currentPolicy(), false);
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
        SnapshotFilterPolicy.Policy policy = currentPolicy();
        GetObjectV2Output output = tosClient.getObject(new GetObjectV2Input()
                .setBucket(bucket)
                .setKey(objectKey(snapshotId)));
        PipedInputStream filteredIn = new PipedInputStream(64 * 1024);
        PipedOutputStream filteredOut = new PipedOutputStream(filteredIn);
        AtomicReference<Throwable> failure = new AtomicReference<>();
        Thread writer = new Thread(() -> {
            try (InputStream source = output.getContent();
                 OutputStream sink = filteredOut) {
                normalizeSnapshotArchive(source, sink, policy, true);
            } catch (Throwable error) {
                failure.set(error);
                try {
                    filteredOut.close();
                } catch (IOException ignored) {
                    // consumer 也会关闭管道，这里主要是让对端尽快看到 EOF
                }
            }
        }, "tos-snapshot-filter-" + snapshotId);
        writer.setDaemon(true);
        writer.start();
        return new FilterInputStream(filteredIn) {
            private void checkFailure() throws IOException {
                Throwable error = failure.get();
                if (error != null) {
                    throw new IOException("快照恢复过滤失败: " + error.getMessage(), error);
                }
            }

            @Override
            public int read() throws IOException {
                int value = super.read();
                if (value < 0) {
                    checkFailure();
                }
                return value;
            }

            @Override
            public int read(byte[] buffer, int offset, int length) throws IOException {
                int count = super.read(buffer, offset, length);
                if (count < 0) {
                    checkFailure();
                }
                return count;
            }

            @Override
            public void close() throws IOException {
                try {
                    super.close();
                } finally {
                    try {
                        filteredOut.close();
                    } catch (IOException ignored) {
                        // 已经关闭
                    }
                    try {
                        writer.join(2000L);
                    } catch (InterruptedException interrupted) {
                        Thread.currentThread().interrupt();
                    }
                    try {
                        output.close();
                    } catch (Exception ignored) {
                        // 关闭远端响应失败不影响已经读取的内容
                    }
                }
            }
        };
    }

    private SnapshotFilterPolicy.Policy currentPolicy() {
        SnapshotFilterPolicy.Policy policy = policySupplier.get();
        if (policy == null) {
            return SnapshotFilterPolicy.Policy.unrestricted();
        }
        return new SnapshotFilterPolicy.Policy(
                policy.allowedPaths() == null ? List.of() : List.copyOf(policy.allowedPaths()),
                policy.excludePaths() == null ? List.of() : List.copyOf(policy.excludePaths()),
                Math.max(0L, policy.maxHydrateBytes()));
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
        normalizeSnapshotArchive(input, output, SnapshotFilterPolicy.Policy.unrestricted(), false);
    }

    static void normalizeSnapshotArchive(
            InputStream input, OutputStream output, List<String> configuredExcludePaths)
            throws IOException {
        normalizeSnapshotArchive(input, output, new SnapshotFilterPolicy.Policy(
                List.of(),
                configuredExcludePaths == null ? List.of() : List.copyOf(configuredExcludePaths),
                0L), false);
    }

    /**
     * 按策略重写 tar：只保留 allowedPaths 命中且未被 excludePaths 排除的普通文件/目录。
     *
     * @param enforceMaxBytes 为 true 时限制输出字节数（恢复进入沙箱）；上传阶段只过滤路径，
     *                        避免把恢复上限误当成“上传失败后永不清理沙箱”
     */
    static void normalizeSnapshotArchive(
            InputStream input, OutputStream output,
            SnapshotFilterPolicy.Policy policy, boolean enforceMaxBytes) throws IOException {
        SnapshotFilterPolicy.Policy effective = policy == null
                ? SnapshotFilterPolicy.Policy.unrestricted() : policy;
        List<String> allowedPathList = effective.allowedPaths() == null
                ? List.of() : effective.allowedPaths();
        List<String> excludePathList = normalizeExcludePaths(effective.excludePaths());
        long maxBytes = enforceMaxBytes ? Math.max(0L, effective.maxHydrateBytes()) : 0L;
        OutputStream limited = maxBytes > 0
                ? new SizeLimitedOutputStream(output, maxBytes) : output;
        try (TarArchiveInputStream tarIn = new TarArchiveInputStream(input);
             TarArchiveOutputStream tarOut = new TarArchiveOutputStream(limited)) {
            tarOut.setLongFileMode(TarArchiveOutputStream.LONGFILE_POSIX);
            TarArchiveEntry entry;
            while ((entry = tarIn.getNextTarEntry()) != null) {
                String name = entry.getName();
                if (".".equals(name) || "./".equals(name) || "/".equals(name)) {
                    continue;
                }
                if (!isSafeArchivePath(name)
                        || entry.isSymbolicLink() || entry.isLink()
                        || isManagedConfigEntry(name)
                        || !matchesAllowedPath(name, allowedPathList)
                        || matchesExcludePath(name, excludePathList)) {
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
     * 是否允许该 tar 条目进入沙箱所需的快照范围。
     *
     * <p>allowedPaths 为空时不限制（兼容旧配置）；配置了白名单后，未命中的文件在恢复时
     * 会被直接丢弃，即使它存在于历史快照中也不会写入沙箱。
     */
    static boolean matchesAllowedPath(String rawName, List<String> allowedPaths) {
        if (allowedPaths == null || allowedPaths.isEmpty()) {
            return true;
        }
        String name = normalizeArchiveName(rawName);
        if (name.isEmpty()) {
            return false;
        }
        for (String raw : allowedPaths) {
            if (raw == null || raw.isBlank()) {
                continue;
            }
            String pattern = normalizeArchiveName(raw.trim());
            if (pattern.isEmpty()) {
                continue;
            }
            if (pattern.endsWith("/")) {
                String directory = pattern.substring(0, pattern.length() - 1);
                if (name.equals(directory) || name.startsWith(directory + "/")) {
                    return true;
                }
                continue;
            }
            if (pattern.indexOf('*') >= 0 || pattern.indexOf('?') >= 0
                    || pattern.indexOf('[') >= 0) {
                try {
                    if (FileSystems.getDefault().getPathMatcher("glob:" + pattern)
                            .matches(Path.of(name))) {
                        return true;
                    }
                } catch (RuntimeException ignored) {
                    // 非法 glob 不放开任何路径
                }
                continue;
            }
            if (name.equals(pattern) || name.startsWith(pattern + "/")) {
                return true;
            }
        }
        return false;
    }

    /** 拒绝绝对路径、路径穿越、NUL 等异常 tar 条目，避免恢复时越出工作区。 */
    static boolean isSafeArchivePath(String rawName) {
        if (rawName == null || rawName.isBlank() || rawName.indexOf('\0') >= 0
                || rawName.startsWith("/") || rawName.startsWith("\\")) {
            return false;
        }
        String normalized = rawName.replace('\\', '/');
        for (String segment : normalized.split("/", -1)) {
            if ("..".equals(segment)) {
                return false;
            }
        }
        return true;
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

    /** 限制输出 tar 总字节数，超限立即中止而不是让后续 readAllBytes 打爆 JVM 堆。 */
    private static final class SizeLimitedOutputStream extends FilterOutputStream {
        private final long limit;
        private long written;

        private SizeLimitedOutputStream(OutputStream out, long limit) {
            super(out);
            this.limit = limit;
        }

        @Override
        public void write(int value) throws IOException {
            ensureCapacity(1);
            out.write(value);
        }

        @Override
        public void write(byte[] buffer, int offset, int length) throws IOException {
            ensureCapacity(length);
            out.write(buffer, offset, length);
        }

        private void ensureCapacity(int incoming) throws IOException {
            if (incoming > 0 && written + incoming > limit) {
                throw new IOException("快照过滤后超过恢复上限 " + limit
                        + " bytes，已拒绝进入沙箱；请在 Nacos 调整 "
                        + "agent-platform.sandbox.snapshot.max-hydrate-bytes 或清理快照内容");
            }
            written += incoming;
        }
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

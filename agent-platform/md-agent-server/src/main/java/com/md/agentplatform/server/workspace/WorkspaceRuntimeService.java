package com.md.agentplatform.server.workspace;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.md.agentplatform.model.agent.entity.AgentWorkspaceEntity;
import com.md.agentplatform.model.workspace.response.WorkspaceRuntimeViews;
import com.md.agentplatform.server.agent.AgentManager;
import com.md.agentplatform.server.config.SandboxProperties;
import com.md.agentplatform.server.controlplane.store.mapper.AgentWorkspaceMapper;
import io.agentscope.core.agent.Agent;
import io.agentscope.core.agent.RuntimeContext;
import io.agentscope.harness.agent.HarnessAgent;
import io.agentscope.harness.agent.sandbox.SandboxIsolationKey;
import io.agentscope.harness.agent.sandbox.SessionSandboxStateStore;
import io.agentscope.harness.agent.sandbox.snapshot.RemoteSnapshotClient;
import io.agentscope.harness.agent.sandbox.snapshot.RemoteSnapshotSpec;
import io.agentscope.harness.agent.sandbox.snapshot.SandboxSnapshotSpec;
import org.apache.commons.compress.archivers.tar.TarArchiveEntry;
import org.apache.commons.compress.archivers.tar.TarArchiveInputStream;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.stereotype.Service;

import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.Comparator;
import java.util.Date;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Pattern;

/**
 * 工作区运行态文件：{@code MEMORY.md} 与 {@code memory/**} 的只读浏览。
 *
 * <p>Sandbox 模式下，TOS 只在会话释放时保存一份完整快照，快照指针则随
 * {@code SandboxState} 保存在 Agent 的状态表中。因此浏览页沿
 * {@code (agent, user, session) -> MySQL state -> snapshot id -> TOS tar} 读取，
 * 不尝试借运行中的 Sandbox 文件系统，也不会为了“看一眼”创建一个新 Sandbox。
 *
 * <p>非 Sandbox 模式继续复用 {@link WorkspaceAdminService} 的 LOCAL / MySQL KV
 * 统一文件系统；这里仅再收窄到运行态白名单并强制只读。
 */
@Service
public class WorkspaceRuntimeService {

    private static final Logger log = LoggerFactory.getLogger(WorkspaceRuntimeService.class);

    private static final String MEMORY_FILE = "MEMORY.md";
    private static final String MEMORY_DIR = "memory";
    private static final int MAX_READ_BYTES = 512 * 1024;
    private static final Pattern USER_ID = Pattern.compile("[A-Za-z0-9_\\-]{1,64}");
    private static final Pattern SESSION_ID = Pattern.compile("[A-Za-z0-9_.:@\\-]{1,255}");

    private static final Comparator<WorkspaceRuntimeViews.EntryRow> ENTRY_ORDER =
            Comparator.comparing((WorkspaceRuntimeViews.EntryRow row) -> !row.directory())
                    .thenComparing(WorkspaceRuntimeViews.EntryRow::name,
                            String.CASE_INSENSITIVE_ORDER);

    private final AgentManager agentManager;
    private final WorkspaceAdminService workspaceAdmin;
    private final WorkspaceRuntimeMapper runtimeMapper;
    private final AgentWorkspaceMapper workspaceMapper;
    private final SandboxProperties sandboxProperties;
    private final ObjectProvider<SandboxSnapshotSpec> snapshotSpecProvider;
    private final ObjectMapper objectMapper;

    public WorkspaceRuntimeService(
            AgentManager agentManager,
            WorkspaceAdminService workspaceAdmin,
            WorkspaceRuntimeMapper runtimeMapper,
            AgentWorkspaceMapper workspaceMapper,
            SandboxProperties sandboxProperties,
            @Qualifier("agentSandboxSnapshotSpec")
            ObjectProvider<SandboxSnapshotSpec> snapshotSpecProvider,
            ObjectMapper objectMapper) {
        this.agentManager = agentManager;
        this.workspaceAdmin = workspaceAdmin;
        this.runtimeMapper = runtimeMapper;
        this.workspaceMapper = workspaceMapper;
        this.sandboxProperties = sandboxProperties;
        this.snapshotSpecProvider = snapshotSpecProvider;
        this.objectMapper = objectMapper;
    }

    public List<WorkspaceRuntimeViews.SessionRow> listSessions(String agentName, String userId) {
        harnessOf(agentName);
        String uid = normalizeUserId(userId);
        return runtimeMapper.listSessions(agentName, uid).stream()
                .map(row -> new WorkspaceRuntimeViews.SessionRow(
                        row.getSessionId(), row.getUserId(), row.getRuns(), row.getLastActiveMs()))
                .toList();
    }

    public WorkspaceRuntimeViews.DirectoryView list(
            String agentName, String userId, String sessionId, String rawPath) {
        HarnessAgent harness = harnessOf(agentName);
        String uid = normalizeUserId(userId);
        String sid = normalizeSessionId(sessionId);
        String dir = normalizeDirectoryPath(rawPath);

        if (sandboxProperties.isEnabled()) {
            SnapshotRef snapshot = resolveSnapshot(harness, uid, sid);
            try (InputStream input = snapshot.client().download(snapshot.id())) {
                return new WorkspaceRuntimeViews.DirectoryView(
                        agentName, uid, sid, dir, "TOS_SNAPSHOT", snapshot.id(),
                        listArchive(input, dir));
            } catch (WorkspaceAdminException e) {
                throw e;
            } catch (Exception e) {
                log.warn("[WorkspaceRuntime] 读取 TOS 快照目录失败 agent={} user={} session={} path={}: {}",
                        agentName, uid, sid, dir, e.getMessage());
                throw new WorkspaceAdminException(
                        "读取运行态快照失败（" + snapshot.id() + "）: " + e.getMessage());
            }
        }

        var dirView = workspaceAdmin.listDir(agentName, uid, rawPath);
        List<WorkspaceRuntimeViews.EntryRow> entries = dirView.entries().stream()
                .filter(row -> isRuntimePath(row.path(), row.directory()))
                .map(row -> new WorkspaceRuntimeViews.EntryRow(
                        row.name(), row.path(), row.directory(), row.size(),
                        parseMillis(row.modifiedAt()), true))
                .toList();
        return new WorkspaceRuntimeViews.DirectoryView(
                agentName, uid, sid, dir, localSource(agentName), null, entries);
    }

    public WorkspaceRuntimeViews.FileView read(
            String agentName, String userId, String sessionId, String rawPath) {
        HarnessAgent harness = harnessOf(agentName);
        String uid = normalizeUserId(userId);
        String sid = normalizeSessionId(sessionId);
        String path = normalizeFilePath(rawPath);

        if (sandboxProperties.isEnabled()) {
            SnapshotRef snapshot = resolveSnapshot(harness, uid, sid);
            try (InputStream input = snapshot.client().download(snapshot.id())) {
                ArchiveFile file = readArchiveFile(input, path);
                return new WorkspaceRuntimeViews.FileView(
                        agentName, uid, sid, path, file.content(), file.sizeBytes(),
                        file.modifiedAtMs(), "TOS_SNAPSHOT", snapshot.id(),
                        file.truncated(), true);
            } catch (WorkspaceAdminException e) {
                throw e;
            } catch (Exception e) {
                log.warn("[WorkspaceRuntime] 读取 TOS 快照文件失败 agent={} user={} session={} path={}: {}",
                        agentName, uid, sid, path, e.getMessage());
                throw new WorkspaceAdminException(
                        "读取运行态快照失败（" + snapshot.id() + "）: " + e.getMessage());
            }
        }

        var file = workspaceAdmin.readFile(agentName, uid, path);
        return new WorkspaceRuntimeViews.FileView(
                agentName, uid, sid, path, file.content(), file.size(),
                null, localSource(agentName), null, file.truncated(), true);
    }

    private SnapshotRef resolveSnapshot(HarnessAgent harness, String userId, String sessionId) {
        if (harness.getStateStore() == null) {
            throw new WorkspaceAdminException(
                    "该 Agent 没有状态存储，无法定位运行态快照", true);
        }
        RuntimeContext context = RuntimeContext.builder()
                .userId(userId)
                .sessionId(sessionId)
                .build();
        SandboxIsolationKey key = SandboxIsolationKey.resolve(
                sandboxProperties.getIsolationScope(), context, harness.getAgentId())
                .orElseThrow(() -> new WorkspaceAdminException(
                        "当前 Sandbox 隔离范围无法定位到会话快照", true));
        SessionSandboxStateStore stateStore =
                new SessionSandboxStateStore(harness.getStateStore(), harness.getAgentId());
        String stateJson;
        try {
            stateJson = stateStore.load(key).orElseThrow(() -> new WorkspaceAdminException(
                    "该会话还没有运行态快照。完成一次 Agent 调用后再查看。", true));
        } catch (WorkspaceAdminException e) {
            throw e;
        } catch (Exception e) {
            throw new WorkspaceAdminException("读取 Sandbox 状态失败: " + e.getMessage());
        }

        String snapshotId = snapshotIdFromState(objectMapper, stateJson);
        SandboxSnapshotSpec spec = snapshotSpecProvider.getIfAvailable();
        if (!(spec instanceof RemoteSnapshotSpec remote)) {
            throw new WorkspaceAdminException("当前 Sandbox 快照不是 TOS 远程快照");
        }
        RemoteSnapshotClient client = remote.getClient();
        if (!snapshotId.isBlank() && !existsQuietly(client, snapshotId)) {
            throw new WorkspaceAdminException(
                    "运行态快照对象不存在，可能已被清理: " + snapshotId, true);
        }
        return new SnapshotRef(client, snapshotId);
    }

    static String snapshotIdFromState(ObjectMapper objectMapper, String stateJson) {
        try {
            JsonNode snapshot = objectMapper.readTree(stateJson).path("snapshot");
            JsonNode id = snapshot.path("id");
            if (snapshot.isTextual()) {
                id = snapshot;
            }
            if (!id.isTextual() || id.asText().isBlank()) {
                throw new WorkspaceAdminException(
                        "Sandbox 状态中没有可用的快照指针", true);
            }
            return id.asText();
        } catch (WorkspaceAdminException e) {
            throw e;
        } catch (Exception e) {
            throw new WorkspaceAdminException("解析 Sandbox 快照指针失败: " + e.getMessage());
        }
    }

    private static boolean existsQuietly(RemoteSnapshotClient client, String snapshotId) {
        try {
            return client.exists(snapshotId);
        } catch (Exception e) {
            return true;
        }
    }

    static List<WorkspaceRuntimeViews.EntryRow> listArchive(InputStream input, String directory)
            throws Exception {
        Map<String, Accumulator> children = new LinkedHashMap<>();
        try (TarArchiveInputStream tar = new TarArchiveInputStream(input)) {
            TarArchiveEntry entry;
            while ((entry = tar.getNextTarEntry()) != null) {
                String path = archivePath(entry.getName());
                if (path == null || !isRuntimePath(path, entry.isDirectory())) {
                    continue;
                }
                addVisibleChild(children, path, entry, directory);
            }
        }
        return children.values().stream()
                .map(Accumulator::toView)
                .sorted(ENTRY_ORDER)
                .toList();
    }

    static ArchiveFile readArchiveFile(InputStream input, String wantedPath) throws Exception {
        try (TarArchiveInputStream tar = new TarArchiveInputStream(input)) {
            TarArchiveEntry entry;
            while ((entry = tar.getNextTarEntry()) != null) {
                if (!entry.isFile() || !wantedPath.equals(archivePath(entry.getName()))) {
                    continue;
                }
                byte[] all = tar.readNBytes(MAX_READ_BYTES + 1);
                boolean truncated = all.length > MAX_READ_BYTES;
                int length = Math.min(all.length, MAX_READ_BYTES);
                return new ArchiveFile(
                        new String(all, 0, length, StandardCharsets.UTF_8),
                        entry.getSize() >= 0 ? entry.getSize() : all.length,
                        modifiedAt(entry), truncated);
            }
        }
        throw new WorkspaceAdminException("运行态快照中没有这个文件: " + wantedPath, true);
    }

    private static void addVisibleChild(
            Map<String, Accumulator> children,
            String path,
            TarArchiveEntry entry,
            String directory) {
        if (directory.isEmpty()) {
            if (MEMORY_FILE.equals(path)) {
                children.put(MEMORY_FILE, Accumulator.file(
                        MEMORY_FILE, MEMORY_FILE, entry));
            } else if (MEMORY_DIR.equals(path) || path.startsWith(MEMORY_DIR + "/")) {
                children.computeIfAbsent(MEMORY_DIR,
                        ignored -> Accumulator.directory(MEMORY_DIR, MEMORY_DIR));
            }
            return;
        }

        String prefix = directory + "/";
        if (!path.startsWith(prefix)) {
            return;
        }
        String remainder = path.substring(prefix.length());
        if (remainder.isEmpty()) {
            return;
        }
        int slash = remainder.indexOf('/');
        boolean nested = slash >= 0;
        String name = nested ? remainder.substring(0, slash) : remainder;
        String childPath = prefix + name;
        if (nested || entry.isDirectory()) {
            children.merge(childPath, Accumulator.directory(name, childPath),
                    Accumulator::preferDirectory);
        } else {
            children.putIfAbsent(childPath, Accumulator.file(name, childPath, entry));
        }
    }

    static String archivePath(String raw) {
        if (raw == null) {
            return null;
        }
        String path = raw.replace('\\', '/');
        while (path.startsWith("./")) {
            path = path.substring(2);
        }
        while (path.startsWith("/")) {
            path = path.substring(1);
        }
        if (path.isEmpty() || ".".equals(path)) {
            return null;
        }
        try {
            return new WorkspacePathGuard().validate(path);
        } catch (WorkspacePathException e) {
            return null;
        }
    }

    private HarnessAgent harnessOf(String agentName) {
        if (agentName == null || agentName.isBlank()) {
            throw new WorkspaceAdminException("agentName 不能为空");
        }
        Agent agent = agentManager.get(agentName);
        if (agent == null) {
            throw new WorkspaceAdminException("agent 不存在或未装配: " + agentName, true);
        }
        if (!(agent instanceof HarnessAgent harness)) {
            throw new WorkspaceAdminException("只有 HARNESS agent 有运行态工作区: " + agentName);
        }
        return harness;
    }

    private String normalizeDirectoryPath(String rawPath) {
        if (rawPath == null || rawPath.isBlank() || "/".equals(rawPath.trim())) {
            return "";
        }
        String path = new WorkspacePathGuard().validate(rawPath);
        if (!MEMORY_DIR.equals(path) && !path.startsWith(MEMORY_DIR + "/")) {
            throw new WorkspacePathException("运行态目录只允许 memory/: " + path);
        }
        return path;
    }

    private String normalizeFilePath(String rawPath) {
        if (rawPath == null || rawPath.isBlank()) {
            throw new WorkspacePathException("文件路径不能为空");
        }
        String path = new WorkspacePathGuard().validate(rawPath);
        if (MEMORY_FILE.equals(path)) {
            return path;
        }
        if (path.startsWith(MEMORY_DIR + "/") && path.length() > MEMORY_DIR.length() + 1) {
            return path;
        }
        throw new WorkspacePathException(
                "运行态文件只允许 MEMORY.md 与 memory/** : " + path);
    }

    private static boolean isRuntimePath(String path, boolean directory) {
        return MEMORY_FILE.equals(path) && !directory
                || MEMORY_DIR.equals(path) && directory
                || path.startsWith(MEMORY_DIR + "/");
    }

    private String localSource(String agentName) {
        AgentWorkspaceEntity meta = workspaceMapper.selectById(agentName);
        return meta != null && "REMOTE".equalsIgnoreCase(meta.getFsBackend())
                ? "MYSQL_KV" : "LOCAL";
    }

    private static String normalizeUserId(String userId) {
        if (userId == null || userId.isBlank()) {
            throw new WorkspaceAdminException("查看运行态文件必须指定 userId");
        }
        String value = userId.trim();
        if (!USER_ID.matcher(value).matches()) {
            throw new WorkspaceAdminException(
                    "userId 非法（只允许字母、数字、下划线、连字符，1-64 位）: " + userId);
        }
        return value;
    }

    private static String normalizeSessionId(String sessionId) {
        if (sessionId == null || sessionId.isBlank()) {
            throw new WorkspaceAdminException("查看运行态文件必须指定 sessionId");
        }
        String value = sessionId.trim();
        if (!SESSION_ID.matcher(value).matches()) {
            throw new WorkspaceAdminException("sessionId 含非法字符: " + sessionId);
        }
        return value;
    }

    private static Long parseMillis(String value) {
        if (value == null || value.isBlank()) {
            return null;
        }
        try {
            return Instant.parse(value).toEpochMilli();
        } catch (Exception e) {
            return null;
        }
    }

    private static Long modifiedAt(TarArchiveEntry entry) {
        Date date = entry.getLastModifiedDate();
        return date == null ? null : date.getTime();
    }

    private record SnapshotRef(RemoteSnapshotClient client, String id) {
    }

    static record ArchiveFile(
            String content, long sizeBytes, Long modifiedAtMs, boolean truncated) {
    }

    private static final class Accumulator {
        private final String name;
        private final String path;
        private boolean directory;
        private long sizeBytes;
        private Long modifiedAtMs;

        private Accumulator(String name, String path, boolean directory,
                            long sizeBytes, Long modifiedAtMs) {
            this.name = name;
            this.path = path;
            this.directory = directory;
            this.sizeBytes = sizeBytes;
            this.modifiedAtMs = modifiedAtMs;
        }

        static Accumulator file(String name, String path, TarArchiveEntry entry) {
            return new Accumulator(name, path, false,
                    Math.max(0, entry.getSize()), modifiedAt(entry));
        }

        static Accumulator directory(String name, String path) {
            return new Accumulator(name, path, true, 0, null);
        }

        static Accumulator preferDirectory(Accumulator left, Accumulator right) {
            return left.directory ? left : right;
        }

        WorkspaceRuntimeViews.EntryRow toView() {
            return new WorkspaceRuntimeViews.EntryRow(
                    name, path, directory, sizeBytes, modifiedAtMs, true);
        }
    }
}

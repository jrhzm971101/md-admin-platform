package com.md.agentplatform.server.workspace;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.md.agentplatform.model.workspace.response.WorkspaceRuntimeViews;
import com.md.agentplatform.server.agent.AgentManager;
import com.md.agentplatform.server.agent.AgentDefinitionResolver;
import com.md.agentplatform.server.config.PlatformRuntimeProperties;
import com.md.agentplatform.server.config.SandboxProperties;
import com.md.agentplatform.server.sandbox.SessionReusableKubernetesSandboxClient;
import io.agentscope.core.agent.Agent;
import io.agentscope.core.agent.RuntimeContext;
import io.agentscope.harness.agent.HarnessAgent;
import io.agentscope.harness.agent.IsolationScope;
import io.agentscope.harness.agent.sandbox.ExecResult;
import io.agentscope.harness.agent.sandbox.Sandbox;
import io.agentscope.harness.agent.sandbox.SandboxIsolationKey;
import io.agentscope.harness.agent.sandbox.SandboxState;
import io.agentscope.harness.agent.sandbox.SessionSandboxStateStore;
import io.agentscope.harness.agent.sandbox.snapshot.RemoteSnapshotClient;
import io.agentscope.harness.agent.sandbox.snapshot.RemoteSnapshotSpec;
import io.agentscope.harness.agent.sandbox.snapshot.SandboxSnapshotSpec;
import io.agentscope.harness.agent.workspace.WorkspaceManager;
import org.apache.commons.compress.archivers.tar.TarArchiveEntry;
import org.apache.commons.compress.archivers.tar.TarArchiveInputStream;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.stereotype.Service;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.attribute.BasicFileAttributes;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Base64;
import java.util.Comparator;
import java.util.Date;
import java.util.LinkedHashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;

/**
 * 工作区运行态文件：{@code MEMORY.md} 与 {@code memory/**} 的只读浏览。
 *
 * <p>HARNESS 在 sandbox-backed filesystem 下会把 memory 文件路由到宿主工作区
 * （{@code MEMORY.md} 与 {@code memory/**}），因此 Sandbox 模式也直接从工作区 PVC 读取，
 * 与框架的权威写入位置保持一致；TOS 沙箱快照只作为工作区文件快照，不包含这部分记忆。
 *
 * <p>非 Sandbox 模式继续复用 {@link WorkspaceAdminService} 的 LOCAL / MySQL KV
 * 统一文件系统；这里仅再收窄到运行态白名单并强制只读。
 */
@Service
public class WorkspaceRuntimeService {

    private static final Logger log = LoggerFactory.getLogger(WorkspaceRuntimeService.class);

    private static final String MEMORY_FILE = "MEMORY.md";
    private static final String MEMORY_DIR = "memory";
    private static final Pattern USER_ID = Pattern.compile("[A-Za-z0-9_\\-]{1,64}");
    private static final Pattern SESSION_ID = Pattern.compile("[A-Za-z0-9_.:@\\-]{1,255}");

    private static final Comparator<WorkspaceRuntimeViews.EntryRow> ENTRY_ORDER =
            Comparator.comparing((WorkspaceRuntimeViews.EntryRow row) -> !row.directory())
                    .thenComparing(WorkspaceRuntimeViews.EntryRow::name,
                            String.CASE_INSENSITIVE_ORDER);

    private final AgentManager agentManager;
    private final AgentDefinitionResolver definitionResolver;
    private final SessionReusableKubernetesSandboxClient sandboxClient;
    private final WorkspaceAdminService workspaceAdmin;
    private final WorkspaceRuntimeMapper runtimeMapper;
    private final SandboxProperties sandboxProperties;
    private final PlatformRuntimeProperties runtimeProperties;
    private final ObjectProvider<SandboxSnapshotSpec> snapshotSpecProvider;
    private final ObjectMapper objectMapper;

    public WorkspaceRuntimeService(
            AgentManager agentManager,
            AgentDefinitionResolver definitionResolver,
            SessionReusableKubernetesSandboxClient sandboxClient,
            WorkspaceAdminService workspaceAdmin,
            WorkspaceRuntimeMapper runtimeMapper,
            SandboxProperties sandboxProperties,
            PlatformRuntimeProperties runtimeProperties,
            @Qualifier("agentSandboxSnapshotSpec")
            ObjectProvider<SandboxSnapshotSpec> snapshotSpecProvider,
            ObjectMapper objectMapper) {
        this.agentManager = agentManager;
        this.definitionResolver = definitionResolver;
        this.sandboxClient = sandboxClient;
        this.workspaceAdmin = workspaceAdmin;
        this.runtimeMapper = runtimeMapper;
        this.sandboxProperties = sandboxProperties;
        this.runtimeProperties = runtimeProperties;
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
        List<VisibleRule> rules = visibleRules();
        String dir = normalizeDirectoryPath(rawPath, rules);

        if (sandboxProperties.isEnabled()) {
            IsolationScope isolationScope = isolationScope(agentName);
            boolean memoryOnly = MEMORY_DIR.equals(dir) || dir.startsWith(MEMORY_DIR + "/");
            List<WorkspaceRuntimeViews.EntryRow> entries = new ArrayList<>();
            boolean localPresent = false;
            if ((dir.isEmpty() || memoryOnly) && hasMemoryRule(rules)) {
                List<WorkspaceRuntimeViews.EntryRow> local = listLocalRuntime(
                        runtimeMemoryRoot(harness, isolationScope, uid, sid), dir).stream()
                        .filter(entry -> visible(entry.path(), entry.directory(), rules))
                        .toList();
                entries.addAll(local);
                localPresent = !local.isEmpty();
            }

            boolean snapshotRequested = !memoryOnly && (dir.isEmpty() || !isMemoryPath(dir));
            boolean liveSandboxUsed = false;
            boolean snapshotHasEntries = false;
            String snapshotId = null;
            if (snapshotRequested) {
                try {
                    try (LiveSandboxSession live =
                                 tryResumeLiveSandbox(harness, isolationScope, uid, sid)) {
                        if (live != null) {
                            entries.addAll(listLiveSandbox(live.sandbox(), dir, rules, uid, sid));
                            liveSandboxUsed = true;
                        }
                    }
                } catch (Exception liveError) {
                    log.debug("[WorkspaceRuntime] {} / {} 实时沙箱不可用，回退 TOS: {}",
                            agentName, sid, liveError.getMessage());
                }
                if (!liveSandboxUsed) {
                    SnapshotRef snapshot = null;
                    try {
                        snapshot = resolveSnapshot(harness, isolationScope, uid, sid);
                        int before = entries.size();
                        try (InputStream input = snapshot.client().download(snapshot.id())) {
                            entries.addAll(listArchive(
                                    input, dir,
                                    runtimeProperties.getWorkspace().getRuntimeVisiblePaths()));
                        }
                        snapshotHasEntries = entries.size() > before;
                        if (snapshotHasEntries) {
                            snapshotId = snapshot.id();
                        }
                    } catch (WorkspaceAdminException error) {
                        // 根目录仍应能看到 PVC 中的记忆；只有用户明确进入快照目录时才报快照错误。
                        if (!dir.isEmpty() || entries.isEmpty()) {
                            throw error;
                        }
                        log.warn("[WorkspaceRuntime] {} / {} 根目录快照不可用，仅展示本地运行态记忆: {}",
                                agentName, sid, error.getMessage());
                    } catch (Exception error) {
                        if (!dir.isEmpty() || entries.isEmpty()) {
                            throw new WorkspaceAdminException(
                                    "读取 TOS 会话快照失败: " + error.getMessage());
                        }
                        log.warn("[WorkspaceRuntime] {} / {} 读取快照失败，仅展示本地记忆: {}",
                                agentName, sid, error.getMessage());
                    }
                }
            }
            entries.sort(ENTRY_ORDER);
            String source;
            if (memoryOnly) {
                source = "LOCAL";
            } else if (liveSandboxUsed) {
                source = dir.isEmpty() && localPresent ? "LIVE_MIXED" : "LIVE_SANDBOX";
            } else if (snapshotHasEntries) {
                source = dir.isEmpty() && localPresent ? "MIXED" : "TOS_SNAPSHOT";
            } else {
                source = "LOCAL";
            }
            return new WorkspaceRuntimeViews.DirectoryView(
                    agentName, uid, sid, dir, source, snapshotId, entries);
        }

        var dirView = workspaceAdmin.listDir(agentName, uid, rawPath);
        List<WorkspaceRuntimeViews.EntryRow> entries = dirView.entries().stream()
                .filter(row -> visible(row.path(), row.directory(), rules))
                .map(row -> new WorkspaceRuntimeViews.EntryRow(
                        row.name(), row.path(), row.directory(), row.size(),
                        parseMillis(row.modifiedAt()), true))
                .toList();
        return new WorkspaceRuntimeViews.DirectoryView(
                agentName, uid, sid, dir, "LOCAL", null, entries);
    }

    public WorkspaceRuntimeViews.FileView read(
            String agentName, String userId, String sessionId, String rawPath) {
        HarnessAgent harness = harnessOf(agentName);
        String uid = normalizeUserId(userId);
        String sid = normalizeSessionId(sessionId);
        List<VisibleRule> rules = visibleRules();
        String path = normalizeFilePath(rawPath, rules);

        if (sandboxProperties.isEnabled()) {
            IsolationScope isolationScope = isolationScope(agentName);
            if (isMemoryPath(path)) {
                ArchiveFile file = readLocalRuntimeFile(
                        runtimeMemoryRoot(harness, isolationScope, uid, sid),
                        path, runtimeProperties.getWorkspace().getRuntimeReadBytes());
                return new WorkspaceRuntimeViews.FileView(
                        agentName, uid, sid, path, file.content(), file.sizeBytes(),
                        file.modifiedAtMs(), "LOCAL", null, file.truncated(), true);
            }
            try (LiveSandboxSession live =
                         tryResumeLiveSandbox(harness, isolationScope, uid, sid)) {
                if (live != null) {
                    ArchiveFile liveFile = readLiveSandboxFile(
                            live.sandbox(), path,
                            runtimeProperties.getWorkspace().getRuntimeReadBytes(), uid, sid);
                    return new WorkspaceRuntimeViews.FileView(
                            agentName, uid, sid, path, liveFile.content(), liveFile.sizeBytes(),
                            liveFile.modifiedAtMs(), "LIVE_SANDBOX", null,
                            liveFile.truncated(), true);
                }
            } catch (WorkspaceAdminException error) {
                log.debug("[WorkspaceRuntime] {} / {} 实时文件读取失败，回退 TOS: {}",
                        agentName, sid, error.getMessage());
            } catch (Exception error) {
                log.debug("[WorkspaceRuntime] {} / {} 实时沙箱不可用，回退 TOS: {}",
                        agentName, sid, error.getMessage());
            }
            SnapshotRef snapshot = resolveSnapshot(harness, isolationScope, uid, sid);
            ArchiveFile file;
            try (InputStream input = snapshot.client().download(snapshot.id())) {
                file = readArchiveFile(
                        input, path, runtimeProperties.getWorkspace().getRuntimeReadBytes());
            } catch (Exception error) {
                throw new WorkspaceAdminException(
                        "读取 TOS 会话快照文件失败: " + error.getMessage());
            }
            return new WorkspaceRuntimeViews.FileView(
                    agentName, uid, sid, path, file.content(), file.sizeBytes(),
                    file.modifiedAtMs(), "TOS_SNAPSHOT", snapshot.id(), file.truncated(), true);
        }

        var file = workspaceAdmin.readFile(agentName, uid, path);
        return new WorkspaceRuntimeViews.FileView(
                agentName, uid, sid, path, file.content(), file.size(),
                null, "LOCAL", null, file.truncated(), true);
    }

    /**
     * 解析框架真正写入 memory 的宿主目录。
     *
     * <p>HarnessAgent 的 workspace 是 {@code /work/workspace/<agent>}，再按 isolation scope
     * 追加命名空间：SESSION → sessionId，USER → userId，AGENT/GLOBAL → 无前缀。
     */
    Path runtimeMemoryRoot(HarnessAgent harness, String userId, String sessionId) {
        return runtimeMemoryRoot(
                harness, sandboxProperties.getIsolationScope(), userId, sessionId);
    }

    private Path runtimeMemoryRoot(
            HarnessAgent harness,
            IsolationScope isolationScope,
            String userId,
            String sessionId) {
        WorkspaceManager manager = harness.getWorkspaceManager();
        Path agentRoot = manager == null || manager.getWorkspace() == null
                ? null : manager.getWorkspace().toAbsolutePath().normalize();
        if (agentRoot == null) {
            throw new WorkspaceAdminException("该 agent 没有可用的工作区目录");
        }
        return runtimeMemoryRoot(agentRoot, isolationScope, userId, sessionId);
    }

    static Path runtimeMemoryRoot(
            Path agentRoot, IsolationScope isolationScope, String userId, String sessionId) {
        Path root = agentRoot.toAbsolutePath().normalize();
        IsolationScope scope = isolationScope == null ? IsolationScope.SESSION : isolationScope;
        RuntimeContext context = RuntimeContext.builder()
                .userId(userId)
                .sessionId(sessionId)
                .build();
        List<String> namespace = scope.toNamespaceFactory().getNamespace(context);
        for (String segment : namespace) {
            if (segment == null || segment.isBlank()) {
                continue;
            }
            if (segment.contains("/") || segment.contains("\\")
                    || ".".equals(segment) || "..".equals(segment)) {
                throw new WorkspaceAdminException("非法的运行态命名空间: " + segment);
            }
            Path next = root.resolve(segment).normalize();
            if (!next.startsWith(root)) {
                throw new WorkspaceAdminException("运行态命名空间越出工作区: " + segment);
            }
            root = next;
        }
        return root;
    }

    /** 从宿主工作区列出 MEMORY.md / memory/**，不暴露其他工作区文件。 */
    static List<WorkspaceRuntimeViews.EntryRow> listLocalRuntime(Path memoryRoot, String directory) {
        if (memoryRoot == null || !Files.isDirectory(memoryRoot, LinkOption.NOFOLLOW_LINKS)) {
            return List.of();
        }
        Path root = memoryRoot.toAbsolutePath().normalize();
        if (directory == null || directory.isEmpty()) {
            List<WorkspaceRuntimeViews.EntryRow> entries = new java.util.ArrayList<>();
            Path memoryFile = root.resolve(MEMORY_FILE).normalize();
            if (Files.isRegularFile(memoryFile, LinkOption.NOFOLLOW_LINKS)) {
                try {
                    BasicFileAttributes attrs = Files.readAttributes(
                            memoryFile, BasicFileAttributes.class, LinkOption.NOFOLLOW_LINKS);
                    entries.add(new WorkspaceRuntimeViews.EntryRow(
                            MEMORY_FILE, MEMORY_FILE, false, attrs.size(),
                            attrs.lastModifiedTime().toMillis(), true));
                } catch (IOException ignored) {
                    // 文件在读取期间消失时按不存在处理。
                }
            }
            Path memoryDir = root.resolve(MEMORY_DIR).normalize();
            if (Files.isDirectory(memoryDir, LinkOption.NOFOLLOW_LINKS)) {
                entries.add(new WorkspaceRuntimeViews.EntryRow(
                        MEMORY_DIR, MEMORY_DIR, true, 0L, null, true));
            }
            entries.sort(ENTRY_ORDER);
            return entries;
        }
        Path dir = safeResolve(root, directory);
        if (!Files.isDirectory(dir, LinkOption.NOFOLLOW_LINKS)) {
            return List.of();
        }
        List<WorkspaceRuntimeViews.EntryRow> entries = new java.util.ArrayList<>();
        try (java.util.stream.Stream<Path> children = Files.list(dir)) {
            for (Path child : children.toList()) {
                if (Files.isSymbolicLink(child)) {
                    continue;
                }
                BasicFileAttributes attrs = Files.readAttributes(
                        child, BasicFileAttributes.class, LinkOption.NOFOLLOW_LINKS);
                String name = child.getFileName().toString();
                String childPath = directory + "/" + name;
                if (!isMemoryRuntimePath(childPath, attrs.isDirectory())) {
                    continue;
                }
                entries.add(new WorkspaceRuntimeViews.EntryRow(
                        name, childPath, attrs.isDirectory(),
                        attrs.isRegularFile() ? attrs.size() : 0L,
                        attrs.lastModifiedTime().toMillis(), true));
            }
        } catch (IOException e) {
            throw new WorkspaceAdminException(
                    "列运行态目录失败: " + directory + "（" + e.getMessage() + "）");
        }
        entries.sort(ENTRY_ORDER);
        return entries;
    }

    /** 从宿主工作区读取单个运行态文件，超过上限时截断。 */
    static ArchiveFile readLocalRuntimeFile(Path memoryRoot, String path, int maxReadBytes) {
        if (memoryRoot == null || !Files.isDirectory(memoryRoot, LinkOption.NOFOLLOW_LINKS)) {
            throw new WorkspaceAdminException("运行态工作区中没有这个文件: " + path, true);
        }
        Path root = memoryRoot.toAbsolutePath().normalize();
        Path file = safeResolve(root, path);
        if (!Files.isRegularFile(file, LinkOption.NOFOLLOW_LINKS)) {
            throw new WorkspaceAdminException("运行态工作区中没有这个文件: " + path, true);
        }
        try {
            BasicFileAttributes attrs = Files.readAttributes(
                    file, BasicFileAttributes.class, LinkOption.NOFOLLOW_LINKS);
            try (InputStream input = Files.newInputStream(file)) {
                int limit = Math.max(1, maxReadBytes);
                byte[] all = input.readNBytes(limit + 1);
                boolean truncated = all.length > limit;
                int length = Math.min(all.length, limit);
                return new ArchiveFile(
                        new String(all, 0, length, StandardCharsets.UTF_8),
                        Math.max(attrs.size(), 0L),
                        attrs.lastModifiedTime().toMillis(),
                        truncated);
            }
        } catch (IOException e) {
            throw new WorkspaceAdminException(
                    "读取运行态文件失败: " + path + "（" + e.getMessage() + "）");
        }
    }

    private static Path safeResolve(Path root, String relativePath) {
        Path resolved = root.resolve(relativePath).normalize();
        if (!resolved.startsWith(root)) {
            throw new WorkspacePathException("运行态路径越出工作区: " + relativePath);
        }
        return resolved;
    }

    private SnapshotRef resolveSnapshot(
            HarnessAgent harness,
            IsolationScope isolationScope,
            String userId,
            String sessionId) {
        String stateJson = loadSandboxStateJson(harness, isolationScope, userId, sessionId);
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

    private String loadSandboxStateJson(
            HarnessAgent harness,
            IsolationScope isolationScope,
            String userId,
            String sessionId) {
        if (harness.getStateStore() == null) {
            throw new WorkspaceAdminException(
                    "该 Agent 没有状态存储，无法定位运行态快照", true);
        }
        RuntimeContext context = RuntimeContext.builder()
                .userId(userId)
                .sessionId(sessionId)
                .build();
        SandboxIsolationKey key = SandboxIsolationKey.resolve(
                isolationScope, context, harness.getAgentId())
                .orElseThrow(() -> new WorkspaceAdminException(
                        "当前 Sandbox 隔离范围无法定位到会话快照", true));
        SessionSandboxStateStore stateStore =
                new SessionSandboxStateStore(harness.getStateStore(), harness.getAgentId());
        try {
            return stateStore.load(key).orElseThrow(() -> new WorkspaceAdminException(
                    "该会话还没有运行态沙箱。完成一次 Agent 调用后再查看。", true));
        } catch (WorkspaceAdminException e) {
            throw e;
        } catch (Exception e) {
            throw new WorkspaceAdminException("读取 Sandbox 状态失败: " + e.getMessage());
        }
    }

    private LiveSandboxSession tryResumeLiveSandbox(
            HarnessAgent harness,
            IsolationScope isolationScope,
            String userId,
            String sessionId) {
        String stateJson = loadSandboxStateJson(harness, isolationScope, userId, sessionId);
        SandboxState state = sandboxClient.deserializeState(
                stateJson, snapshotSpecProvider.getIfAvailable());
        Sandbox sandbox = sandboxClient.resume(state);
        return new LiveSandboxSession(sandbox);
    }

    private List<WorkspaceRuntimeViews.EntryRow> listLiveSandbox(
            Sandbox sandbox,
            String directory,
            List<VisibleRule> rules,
            String userId,
            String sessionId) throws Exception {
        String root = notBlank(sandboxProperties.getWorkspaceRoot())
                ? sandboxProperties.getWorkspaceRoot().trim()
                : "/workspace";
        while (root.length() > 1 && root.endsWith("/")) {
            root = root.substring(0, root.length() - 1);
        }
        String absolute = directory.isEmpty() ? root : root + "/" + directory;
        String command = "find " + q(absolute)
                + " -mindepth 1 -maxdepth 1 -printf '%y\\037%s\\037%T@\\037%P\\n'";
        ExecResult result = sandbox.exec(
                RuntimeContext.builder().userId(userId).sessionId(sessionId).build(),
                command, 30);
        if (result == null || !result.ok()) {
            throw new WorkspaceAdminException(
                    "读取实时沙箱目录失败: "
                            + (result == null ? "sandbox exec returned null"
                            : brief(result.combinedOutput())));
        }
        List<WorkspaceRuntimeViews.EntryRow> rows = new ArrayList<>();
        for (String line : lines(result.stdout())) {
            String[] columns = line.split("\\u001f", -1);
            if (columns.length < 4 || !"d".equals(columns[0]) && !"f".equals(columns[0])) {
                continue;
            }
            String name = columns[3];
            String path = directory.isEmpty() ? name : directory + "/" + name;
            if (isMemoryRuntimePath(path, "d".equals(columns[0]))
                    || archivePath(path) == null
                    || !visible(path, "d".equals(columns[0]), rules)) {
                continue;
            }
            Long modifiedAtMs = null;
            try {
                modifiedAtMs = (long) (Double.parseDouble(columns[2]) * 1000d);
            } catch (NumberFormatException ignored) {
                // mtime 只用于展示，解析失败不阻断列目录。
            }
            long size = 0L;
            if ("f".equals(columns[0])) {
                try {
                    size = Long.parseLong(columns[1]);
                } catch (NumberFormatException ignored) {
                    size = 0L;
                }
            }
            rows.add(new WorkspaceRuntimeViews.EntryRow(
                    name, path, "d".equals(columns[0]), size, modifiedAtMs, true));
        }
        return rows;
    }

    private ArchiveFile readLiveSandboxFile(
            Sandbox sandbox,
            String relativePath,
            int maxReadBytes,
            String userId,
            String sessionId) throws Exception {
        String root = notBlank(sandboxProperties.getWorkspaceRoot())
                ? sandboxProperties.getWorkspaceRoot().trim()
                : "/workspace";
        while (root.length() > 1 && root.endsWith("/")) {
            root = root.substring(0, root.length() - 1);
        }
        String absolute = root + "/" + relativePath;
        RuntimeContext context =
                RuntimeContext.builder().userId(userId).sessionId(sessionId).build();
        ExecResult stat = sandbox.exec(
                context, "stat -c '%F\\037%s\\037%Y' -- " + q(absolute), 15);
        if (stat == null || !stat.ok()) {
            throw new WorkspaceAdminException(
                    "实时沙箱中不存在该文件: " + relativePath);
        }
        String[] metadata = lines(stat.stdout()).stream().findFirst()
                .orElse("").split("\\u001f", -1);
        if (metadata.length < 3 || !metadata[0].contains("regular")) {
            throw new WorkspaceAdminException("实时沙箱路径不是普通文件: " + relativePath);
        }
        long size;
        long modifiedSeconds;
        try {
            size = Long.parseLong(metadata[1]);
            modifiedSeconds = Long.parseLong(metadata[2]);
        } catch (NumberFormatException error) {
            throw new WorkspaceAdminException("解析实时文件元信息失败: " + relativePath);
        }
        int limit = Math.max(1, maxReadBytes);
        ExecResult read = sandbox.exec(
                context, "head -c " + (limit + 1) + " -- " + q(absolute) + " | base64", 30);
        if (read == null || !read.ok()) {
            throw new WorkspaceAdminException("读取实时沙箱文件失败: " + relativePath);
        }
        byte[] decoded = Base64.getMimeDecoder().decode(read.stdout());
        boolean truncated = decoded.length > limit || size > limit;
        int length = Math.min(decoded.length, limit);
        return new ArchiveFile(
                new String(decoded, 0, length, StandardCharsets.UTF_8),
                size, modifiedSeconds * 1000L, truncated);
    }

    private static boolean notBlank(String value) {
        return value != null && !value.isBlank();
    }

    private static String q(String value) {
        return "'" + (value == null ? "" : value.replace("'", "'\"'\"'")) + "'";
    }

    private static String brief(String value) {
        String normalized = value == null ? "" : value.replaceAll("\\s+", " ").trim();
        return normalized.length() <= 300 ? normalized : normalized.substring(0, 300) + "...";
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

    private static List<String> lines(String value) {
        if (value == null || value.isBlank()) {
            return List.of();
        }
        return value.lines()
                .map(String::trim)
                .filter(line -> !line.isBlank())
                .toList();
    }

    static List<WorkspaceRuntimeViews.EntryRow> listArchive(InputStream input, String directory)
            throws Exception {
        return listArchive(input, directory, List.of("memory/", "MEMORY.md"));
    }

    static List<WorkspaceRuntimeViews.EntryRow> listArchive(
            InputStream input, String directory, List<String> visiblePaths) throws Exception {
        List<VisibleRule> rules = parseVisibleRules(visiblePaths);
        Map<String, Accumulator> children = new LinkedHashMap<>();
        try (TarArchiveInputStream tar = new TarArchiveInputStream(input)) {
            TarArchiveEntry entry;
            while ((entry = tar.getNextTarEntry()) != null) {
                String path = archivePath(entry.getName());
                if (path == null || !visible(path, entry.isDirectory(), rules)) {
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
        return readArchiveFile(
                input, wantedPath,
                new PlatformRuntimeProperties.Workspace().getRuntimeReadBytes());
    }

    private static ArchiveFile readArchiveFile(
            InputStream input, String wantedPath, int maxReadBytes) throws Exception {
        try (TarArchiveInputStream tar = new TarArchiveInputStream(input)) {
            TarArchiveEntry entry;
            while ((entry = tar.getNextTarEntry()) != null) {
                if (!entry.isFile() || !wantedPath.equals(archivePath(entry.getName()))) {
                    continue;
                }
                byte[] all = tar.readNBytes(maxReadBytes + 1);
                boolean truncated = all.length > maxReadBytes;
                int length = Math.min(all.length, maxReadBytes);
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
        String remainder = directory.isEmpty() ? path : path.startsWith(directory + "/")
                ? path.substring(directory.length() + 1) : null;
        if (remainder == null || remainder.isEmpty()) {
            return;
        }
        int slash = remainder.indexOf('/');
        boolean nested = slash >= 0;
        String name = nested ? remainder.substring(0, slash) : remainder;
        String childPath = directory.isEmpty() ? name : directory + "/" + name;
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
        String[] segments = path.split("/", -1);
        if (segments.length > 32) {
            return null;
        }
        for (String segment : segments) {
            if (segment.isEmpty() || ".".equals(segment) || "..".equals(segment)
                    || segment.startsWith(".") || segment.length() > 240
                    || segment.indexOf('\0') >= 0 || segment.indexOf(':') >= 0
                    || segment.codePoints().anyMatch(Character::isISOControl)) {
                return null;
            }
        }
        return path;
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

    private IsolationScope isolationScope(String agentName) {
        var definition = definitionResolver.resolve(agentName);
        String configured = definition == null ? null : definition.getIsolationScope();
        if (configured == null || configured.isBlank()) {
            return sandboxProperties.getIsolationScope();
        }
        try {
            return IsolationScope.valueOf(configured.trim().toUpperCase(java.util.Locale.ROOT));
        } catch (IllegalArgumentException error) {
            throw new WorkspaceAdminException(
                    "Agent " + agentName + " 的 isolation-scope 非法: " + configured);
        }
    }

    private String normalizeDirectoryPath(String rawPath, List<VisibleRule> rules) {
        if (rawPath == null || rawPath.isBlank() || "/".equals(rawPath.trim())) {
            return "";
        }
        String path = archivePath(rawPath);
        if (path == null) {
            throw new WorkspacePathException("运行态目录路径非法: " + rawPath);
        }
        if (!visible(path, true, rules)) {
            throw new WorkspacePathException("运行态目录未在 Nacos 可见范围中开放: " + path);
        }
        return path;
    }

    private String normalizeFilePath(String rawPath, List<VisibleRule> rules) {
        if (rawPath == null || rawPath.isBlank()) {
            throw new WorkspacePathException("文件路径不能为空");
        }
        String path = archivePath(rawPath);
        if (path == null) {
            throw new WorkspacePathException("运行态文件路径非法: " + rawPath);
        }
        if (!visible(path, false, rules)) {
            throw new WorkspacePathException("运行态文件未在 Nacos 可见范围中开放: " + path);
        }
        return path;
    }

    private static boolean isMemoryPath(String path) {
        return MEMORY_FILE.equals(path) || path.startsWith(MEMORY_DIR + "/");
    }

    private static boolean isMemoryRuntimePath(String path, boolean directory) {
        return MEMORY_FILE.equals(path) && !directory
                || MEMORY_DIR.equals(path) && directory
                || path.startsWith(MEMORY_DIR + "/");
    }

    private List<VisibleRule> visibleRules() {
        return parseVisibleRules(runtimeProperties.getWorkspace().getRuntimeVisiblePaths());
    }

    static List<VisibleRule> parseVisibleRules(List<String> configured) {
        if (configured == null || configured.isEmpty()) {
            return List.of();
        }
        Set<VisibleRule> rules = new LinkedHashSet<>();
        for (String raw : configured) {
            String value = raw == null ? "" : raw.trim();
            if (value.isEmpty() || value.startsWith("/") || value.contains("\\")) {
                throw new IllegalArgumentException(
                        "agent-platform.runtime.workspace.runtime-visible-paths 存在非法路径: " + raw);
            }
            boolean directory = value.endsWith("/");
            while (value.endsWith("/")) {
                value = value.substring(0, value.length() - 1);
            }
            String path = archivePath(value);
            if (path == null || path.indexOf('*') >= 0 || path.indexOf('?') >= 0
                    || path.indexOf('[') >= 0 || path.indexOf(']') >= 0) {
                throw new IllegalArgumentException(
                        "agent-platform.runtime.workspace.runtime-visible-paths 存在非法路径: " + raw);
            }
            rules.add(new VisibleRule(path, directory));
        }
        return List.copyOf(rules);
    }

    private static boolean visible(
            String path, boolean directory, List<VisibleRule> rules) {
        for (VisibleRule rule : rules) {
            if (rule.directory()) {
                if (path.equals(rule.path()) || path.startsWith(rule.path() + "/")) {
                    return true;
                }
                // 让根目录和中间目录可进入，例如配置 outputs/reports/ 时仍能看到 outputs/。
                if (directory && rule.path().startsWith(path + "/")) {
                    return true;
                }
            } else if (path.equals(rule.path())) {
                return true;
            }
        }
        return false;
    }

    private static boolean hasMemoryRule(List<VisibleRule> rules) {
        for (VisibleRule rule : rules) {
            if (rule.directory()
                    && (MEMORY_DIR.equals(rule.path())
                    || rule.path().startsWith(MEMORY_DIR + "/"))) {
                return true;
            }
        }
        return false;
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

    record VisibleRule(String path, boolean directory) {
    }

    private static final class LiveSandboxSession implements AutoCloseable {
        private final Sandbox sandbox;

        private LiveSandboxSession(Sandbox sandbox) {
            this.sandbox = sandbox;
        }

        Sandbox sandbox() {
            return sandbox;
        }

        @Override
        public void close() {
            try {
                // resume() 返回的 SESSION 复用包装器不会删除 claim，只关闭本次文件观察连接。
                sandbox.shutdown();
            } catch (Exception error) {
                log.debug("[WorkspaceRuntime] 关闭实时沙箱观察连接失败: {}",
                        error.getMessage());
            }
        }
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

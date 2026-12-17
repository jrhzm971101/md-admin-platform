package com.md.agentplatform.server.workspace;

import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import com.md.agentplatform.model.agent.entity.AgentWorkspaceEntity;
import com.md.agentplatform.model.workspace.model.WorkspaceConfigScope;
import com.md.agentplatform.model.workspace.response.WorkspaceConfigCatalogRow;
import com.md.agentplatform.model.workspace.response.WorkspaceConfigFileRow;
import com.md.agentplatform.model.workspace.response.WorkspaceConfigVersionRow;
import com.md.agentplatform.model.workspace.response.WorkspaceConfigViews;
import com.md.agentplatform.model.common.response.PageResult;
import com.md.agentplatform.server.common.PageQuery;
import com.md.agentplatform.server.config.AgentPlatformProperties;
import com.md.agentplatform.server.config.PlatformRuntimeProperties;
import com.md.agentplatform.server.config.SandboxProperties;
import com.md.agentplatform.server.controlplane.store.mapper.AgentWorkspaceMapper;
import io.agentscope.core.agent.RuntimeContext;
import io.agentscope.harness.agent.sandbox.ExecResult;
import io.agentscope.harness.agent.sandbox.Sandbox;
import io.agentscope.harness.agent.sandbox.SandboxFileTransfer;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.Base64;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.regex.Pattern;
import java.util.stream.Stream;

/**
 * 可维护工作区配置的 TOS 仓库。
 *
 * <p>内容写在 TOS，当前版本指针和完整版本历史写在 MySQL。Sandbox 中的文件只是运行时副本：
 * 页面写入提交新 revision，下一次 Agent 调用按 revision 同步到活动 Sandbox。
 */
@Service
public class WorkspaceConfigService {

    private static final Logger log = LoggerFactory.getLogger(WorkspaceConfigService.class);

    public static final String EFFECTIVE_AT_NEXT_CALL = "NEXT_AGENT_CALL";
    private static final Pattern USER_ID = Pattern.compile("[A-Za-z0-9_\\-]{1,64}");
    private static final Pattern ARCHIVE_SUFFIX = Pattern.compile("-\\d{14}$");
    private static final Pattern AGENT_REVISION = Pattern.compile("^a(\\d+):u\\d+$");
    private static final String SYNC_MARKER_PREFIX = "__MD_SYNC_MARKER__";
    private static final int MAX_SANDBOX_SYNC_FILES = 1_000;
    private static final Set<String> TEXT_EXTENSIONS = Set.of(
            ".md", ".txt", ".json", ".yaml", ".yml", ".xml", ".csv", ".properties");

    private final WorkspaceConfigMapper mapper;
    private final AgentWorkspaceMapper agentWorkspaceMapper;
    private final WorkspacePathGuard pathGuard;
    private final AgentPlatformProperties platformProperties;
    private final SandboxProperties sandboxProperties;
    private final PlatformRuntimeProperties runtimeProperties;
    private final ObjectProvider<WorkspaceObjectStore> objectStoreProvider;

    public WorkspaceConfigService(
            WorkspaceConfigMapper mapper,
            AgentWorkspaceMapper agentWorkspaceMapper,
            WorkspacePathGuard pathGuard,
            AgentPlatformProperties platformProperties,
            SandboxProperties sandboxProperties,
            PlatformRuntimeProperties runtimeProperties,
            ObjectProvider<WorkspaceObjectStore> objectStoreProvider) {
        this.mapper = mapper;
        this.agentWorkspaceMapper = agentWorkspaceMapper;
        this.pathGuard = pathGuard;
        this.platformProperties = platformProperties;
        this.sandboxProperties = sandboxProperties;
        this.runtimeProperties = runtimeProperties;
        this.objectStoreProvider = objectStoreProvider;
    }

    public List<WorkspaceConfigViews.AgentRow> listAgents() {
        return toAgentRows(agentWorkspaceMapper.selectList(
                Wrappers.<AgentWorkspaceEntity>lambdaQuery()
                        .orderByAsc(AgentWorkspaceEntity::getAgentName)));
    }

    public PageResult<WorkspaceConfigViews.AgentRow> listAgentsPage(
            String keyword, int page, int size) {
        PageQuery pageQuery = PageQuery.of(page, size);
        var query = Wrappers.<AgentWorkspaceEntity>lambdaQuery()
                .like(keyword != null && !keyword.isBlank(),
                        AgentWorkspaceEntity::getAgentName, keyword == null ? null : keyword.trim());
        long total = agentWorkspaceMapper.selectCount(query);
        List<AgentWorkspaceEntity> entities = agentWorkspaceMapper.selectList(query
                .orderByAsc(AgentWorkspaceEntity::getAgentName)
                .last("LIMIT " + pageQuery.size() + " OFFSET " + pageQuery.offset()));
        return PageResult.of(
                toAgentRows(entities), total, pageQuery.page(), pageQuery.size());
    }

    private List<WorkspaceConfigViews.AgentRow> toAgentRows(
            List<AgentWorkspaceEntity> entities) {
        Map<String, WorkspaceConfigCatalogRow> catalogs = new HashMap<>();
        for (WorkspaceConfigCatalogRow row : mapper.listCatalogs()) {
            if (WorkspaceConfigScope.AGENT.name().equals(row.getScopeType())) {
                catalogs.put(row.getAgentName(), row);
            }
        }
        return entities.stream()
                .map(AgentWorkspaceEntity::getAgentName)
                .filter(name -> name != null && !name.isBlank())
                .distinct()
                .sorted()
                .map(name -> {
                    WorkspaceConfigCatalogRow row = catalogs.get(name);
                    return new WorkspaceConfigViews.AgentRow(
                            name,
                            row == null ? 0 : value(row.getRevision()),
                            row == null ? 0 : value(row.getFileCount()),
                            row == null ? 0 : value(row.getDeletedCount()),
                            row == null ? null : row.getUpdatedAtMs(),
                            sandboxProperties.isEnabled() ? "TOS" : "LOCAL");
                })
                .toList();
    }

    public WorkspaceConfigViews.DirectoryView list(
            String agentName, String scopeType, String scopeId, String rawPath) {
        requireAgent(agentName);
        Scope scope = scope(agentName, scopeType, scopeId);
        String dir = normalizeDirectory(rawPath);
        if (!dir.isEmpty()) {
            pathGuard.assertManaged(dir);
        }

        WorkspaceConfigCatalogRow catalog = mapper.findCatalog(
                agentName, scope.type().name(), scope.id());
        long revision = catalog == null ? 0 : value(catalog.getRevision());
        List<WorkspaceConfigFileRow> files = mapper.listFiles(
                agentName, scope.type().name(), scope.id());
        Map<String, WorkspaceConfigViews.EntryRow> entries = new LinkedHashMap<>();

        if (dir.isEmpty()) {
            for (String name : pathGuard.managedRootDirs()) {
                entries.put(name, new WorkspaceConfigViews.EntryRow(
                        name, name, true, 0, 0, null, null));
            }
        }

        for (WorkspaceConfigFileRow file : files) {
            if (Boolean.TRUE.equals(file.getDeleted())) {
                continue;
            }
            String relative = childPath(dir, file.getLogicalPath());
            if (relative == null) {
                continue;
            }
            String name = relative.contains("/")
                    ? relative.substring(0, relative.indexOf('/'))
                    : relative;
            String child = dir.isEmpty() ? name : dir + "/" + name;
            boolean directory = relative.contains("/");
            WorkspaceConfigViews.EntryRow previous = entries.get(child);
            if (directory) {
                if (previous == null) {
                    entries.put(child, new WorkspaceConfigViews.EntryRow(
                            name, child, true, 0, 0, null, null));
                }
                continue;
            }
            entries.put(child, new WorkspaceConfigViews.EntryRow(
                    name, child, false,
                    value(file.getSizeBytes()), value(file.getEntityVersion()),
                    file.getSha256(), file.getUpdatedAtMs()));
        }
        List<WorkspaceConfigViews.EntryRow> result = new ArrayList<>(entries.values());
        result.sort(Comparator.comparing(WorkspaceConfigViews.EntryRow::directory).reversed()
                .thenComparing(WorkspaceConfigViews.EntryRow::name, String.CASE_INSENSITIVE_ORDER));
        return new WorkspaceConfigViews.DirectoryView(
                agentName, scope.type().name(), scope.id(), dir, revision, result);
    }

    public WorkspaceConfigViews.FileView read(
            String agentName, String scopeType, String scopeId, String rawPath) {
        requireAgent(agentName);
        Scope scope = scope(agentName, scopeType, scopeId);
        String path = normalizeFile(rawPath);
        pathGuard.assertManaged(path);
        WorkspaceConfigFileRow file = mapper.findFile(
                agentName, scope.type().name(), scope.id(), path);
        if (file == null || Boolean.TRUE.equals(file.getDeleted())) {
            throw new WorkspaceConfigException(
                    WorkspaceConfigException.Kind.NOT_FOUND, "配置文件不存在: " + path);
        }
        if (value(file.getSizeBytes()) > maxConfigBytes()) {
            throw new WorkspaceConfigException(
                    WorkspaceConfigException.Kind.INVALID, "配置文件超过在线编辑上限: " + path);
        }
        byte[] bytes = store().get(file.getObjectKey());
        String content = new String(bytes, StandardCharsets.UTF_8);
        return new WorkspaceConfigViews.FileView(
                agentName, scope.type().name(), scope.id(), path, content,
                bytes.length, value(file.getEntityVersion()), "r" + value(file.getRevision()),
                file.getEtag(), file.getSha256(), file.getUpdatedBy(), value(file.getUpdatedAtMs()), false);
    }

    @Transactional
    public WorkspaceConfigViews.SaveResult save(
            String agentName,
            String scopeType,
            String scopeId,
            String rawPath,
            String content,
            Long expectedVersion,
            String operator,
            String changeNote) {
        return saveInternal(agentName, scopeType, scopeId, rawPath, content,
                expectedVersion, actor(operator), changeNote, null);
    }

    private WorkspaceConfigViews.SaveResult saveInternal(
            String agentName,
            String scopeType,
            String scopeId,
            String rawPath,
            String content,
            Long expectedVersion,
            String actor,
            String changeNote,
            String versionAction) {
        if (content == null) {
            throw new WorkspaceConfigException(
                    WorkspaceConfigException.Kind.INVALID, "文件内容不能为 null");
        }
        return saveBytesInternal(
                agentName, scopeType, scopeId, rawPath,
                content.getBytes(StandardCharsets.UTF_8),
                expectedVersion, actor, changeNote, versionAction);
    }

    private WorkspaceConfigViews.SaveResult saveBytesInternal(
            String agentName,
            String scopeType,
            String scopeId,
            String rawPath,
            byte[] bytes,
            Long expectedVersion,
            String actor,
            String changeNote,
            String versionAction) {
        requireAgent(agentName);
        Scope scope = scope(agentName, scopeType, scopeId);
        String path = normalizeFile(rawPath);
        pathGuard.assertWritableFile(path);
        if (bytes == null) {
            throw new WorkspaceConfigException(
                    WorkspaceConfigException.Kind.INVALID, "文件内容不能为 null");
        }
        if (bytes.length > maxConfigBytes()) {
            throw new WorkspaceConfigException(
                    WorkspaceConfigException.Kind.INVALID, "配置文件超过在线编辑上限");
        }

        long now = System.currentTimeMillis();
        long revision = nextRevision(agentName, scope, now);
        WorkspaceConfigFileRow current = mapper.findFile(
                agentName, scope.type().name(), scope.id(), path);
        boolean active = current != null && !Boolean.TRUE.equals(current.getDeleted());
        if (active && expectedVersion == null) {
            throw conflict(path);
        }
        if (active && expectedVersion != value(current.getEntityVersion())) {
            throw conflict(path);
        }
        if (!active && expectedVersion != null && expectedVersion != 0
                && (current == null || expectedVersion != value(current.getEntityVersion()))) {
            throw conflict(path);
        }

        String sha256 = sha256(bytes);
        String objectKey = objectKey(agentName, scope, revision, path);
        WorkspaceObjectStore.StoredObject stored = store().put(
                objectKey, bytes, contentType(path), sha256);

        long entityVersion = current == null ? 1 : value(current.getEntityVersion()) + 1;
        WorkspaceConfigFileRow row = new WorkspaceConfigFileRow();
        row.setAgentName(agentName);
        row.setScopeType(scope.type().name());
        row.setScopeId(scope.id());
        row.setLogicalPath(path);
        row.setObjectKey(objectKey);
        row.setRevision(revision);
        row.setEntityVersion(entityVersion);
        row.setEtag(stored.etag());
        row.setSha256(sha256);
        row.setSizeBytes((long) bytes.length);
        row.setContentType(contentType(path));

        int changed;
        if (current == null) {
            changed = mapper.insertFile(row, actor, now);
        } else {
            row.setEntityVersion(entityVersion);
            changed = mapper.updateFile(row, value(current.getEntityVersion()), actor, now);
        }
        if (changed != 1) {
            throw conflict(path);
        }
        insertVersion(row, versionAction == null ? (active ? "UPDATE" : "CREATE") : versionAction,
                changeNote, actor, now);
        return new WorkspaceConfigViews.SaveResult(
                path, entityVersion, revision, stored.etag(), sha256, bytes.length,
                EFFECTIVE_AT_NEXT_CALL);
    }

    @Transactional
    public WorkspaceConfigViews.DeleteResult delete(
            String agentName,
            String scopeType,
            String scopeId,
            String rawPath,
            String operator) {
        requireAgent(agentName);
        Scope scope = scope(agentName, scopeType, scopeId);
        String path = normalizeFile(rawPath);
        pathGuard.assertManaged(path);
        long now = System.currentTimeMillis();
        long revision = nextRevision(agentName, scope, now);
        String actor = actor(operator);

        List<WorkspaceConfigFileRow> targets = mapper.listFiles(
                        agentName, scope.type().name(), scope.id()).stream()
                .filter(row -> !Boolean.TRUE.equals(row.getDeleted()))
                .filter(row -> row.getLogicalPath().equals(path)
                        || row.getLogicalPath().startsWith(path + "/"))
                .toList();
        if (targets.isEmpty()) {
            throw new WorkspaceConfigException(
                    WorkspaceConfigException.Kind.NOT_FOUND, "配置路径不存在: " + path);
        }
        for (WorkspaceConfigFileRow target : targets) {
            mapper.tombstoneFile(agentName, scope.type().name(), scope.id(),
                    target.getLogicalPath(), revision, actor, now);
            target.setRevision(revision);
            target.setEntityVersion(value(target.getEntityVersion()) + 1);
            insertVersion(target, "DELETE", "删除 " + target.getLogicalPath(), actor, now);
        }
        return new WorkspaceConfigViews.DeleteResult(
                path, targets.size(), revision, EFFECTIVE_AT_NEXT_CALL);
    }

    public List<WorkspaceConfigViews.VersionRow> versions(
            String agentName, String scopeType, String scopeId, String rawPath, int limit) {
        requireAgent(agentName);
        Scope scope = scope(agentName, scopeType, scopeId);
        String path = normalizeFile(rawPath);
        pathGuard.assertManaged(path);
        int defaultLimit = runtimeProperties.getWorkspace().getVersionDefaultLimit();
        int maxLimit = runtimeProperties.getWorkspace().getVersionMaxLimit();
        int size = Math.max(1, Math.min(limit <= 0 ? defaultLimit : limit, maxLimit));
        return mapper.listVersions(agentName, scope.type().name(), scope.id(), path, size).stream()
                .map(row -> new WorkspaceConfigViews.VersionRow(
                        row.getVersionId(), row.getLogicalPath(), value(row.getRevision()),
                        value(row.getEntityVersion()), row.getAction(), row.getObjectKey(),
                        row.getEtag(), row.getSha256(), value(row.getSizeBytes()),
                        row.getChangeNote(), row.getCreatedBy(), value(row.getCreatedAtMs())))
                .toList();
    }

    @Transactional
    public WorkspaceConfigViews.SaveResult rollback(
            String agentName,
            String scopeType,
            String scopeId,
            String rawPath,
            String versionId,
            Long expectedVersion,
            String operator,
            String changeNote) {
        requireAgent(agentName);
        Scope scope = scope(agentName, scopeType, scopeId);
        String path = normalizeFile(rawPath);
        WorkspaceConfigVersionRow version = mapper.findVersion(
                agentName, scope.type().name(), scope.id(), path, versionId);
        if (version == null) {
            throw new WorkspaceConfigException(
                    WorkspaceConfigException.Kind.NOT_FOUND, "配置版本不存在: " + versionId);
        }
        if ("DELETE".equals(version.getAction())) {
            delete(agentName, scope.type().name(), scope.id(), path, operator);
            WorkspaceConfigFileRow current = mapper.findFile(
                    agentName, scope.type().name(), scope.id(), path);
            return new WorkspaceConfigViews.SaveResult(
                    path, value(current == null ? 0L : current.getEntityVersion()),
                    value(current == null ? 0L : current.getRevision()),
                    null, null, 0, EFFECTIVE_AT_NEXT_CALL);
        }
        byte[] bytes = store().get(version.getObjectKey());
        return saveInternal(agentName, scope.type().name(), scope.id(), path,
                new String(bytes, StandardCharsets.UTF_8), expectedVersion, actor(operator),
                changeNote == null || changeNote.isBlank()
                        ? "恢复版本 " + versionId : changeNote,
                "RESTORE");
    }

    public WorkspaceConfigViews.DiffView diff(
            String agentName,
            String scopeType,
            String scopeId,
            String rawPath,
            String fromVersionId,
            String toVersionId) {
        requireAgent(agentName);
        Scope scope = scope(agentName, scopeType, scopeId);
        String path = normalizeFile(rawPath);
        WorkspaceConfigVersionRow from = mapper.findVersion(
                agentName, scope.type().name(), scope.id(), path, fromVersionId);
        WorkspaceConfigVersionRow to = mapper.findVersion(
                agentName, scope.type().name(), scope.id(), path, toVersionId);
        if (from == null || to == null) {
            throw new WorkspaceConfigException(
                    WorkspaceConfigException.Kind.NOT_FOUND, "对比版本不存在");
        }
        String fromContent = versionContent(from);
        String toContent = versionContent(to);
        DiffResult diff = lineDiff(
                fromContent, toContent,
                runtimeProperties.getWorkspace().getConfigDiffLines());
        return new WorkspaceConfigViews.DiffView(
                path, fromVersionId, toVersionId, fromContent, toContent,
                diff.added(), diff.removed(), diff.lines());
    }

    /** 把宿主机工作区里的可维护配置导入 TOS；MySQL 工作区 KV 迁移入口已移除。 */
    @Transactional
    public WorkspaceConfigViews.MigrationResult migrate(
            String agentName, String source, boolean dryRun, String operator) {
        requireAgent(agentName);
        String normalizedSource = source == null ? "LOCAL" : source.trim().toUpperCase(Locale.ROOT);
        if (!"LOCAL".equals(normalizedSource)) {
            throw new WorkspaceConfigException(
                    WorkspaceConfigException.Kind.INVALID,
                    "只支持从宿主机 LOCAL 工作区迁移；MySQL 工作区存储已移除: " + source);
        }
        return migrateLocal(agentName, dryRun, actor(operator));
    }

    /** 在拿到活跃 Sandbox 后，把当前 revision 的配置投影到 /workspace。 */
    public String syncToSandbox(
            String agentName, String userId, io.agentscope.harness.agent.sandbox.Sandbox sandbox) {
        Scope agentScope = new Scope(WorkspaceConfigScope.AGENT, agentName);
        Scope userScope = userId == null || userId.isBlank()
                ? null : new Scope(WorkspaceConfigScope.USER, userId);
        WorkspaceConfigCatalogRow agentCatalog = mapper.findCatalog(
                agentName, agentScope.type().name(), agentScope.id());
        WorkspaceConfigCatalogRow userCatalog = userScope == null ? null : mapper.findCatalog(
                agentName, userScope.type().name(), userScope.id());
        String marker = "a" + value(agentCatalog == null ? null : agentCatalog.getRevision())
                + ":u" + value(userCatalog == null ? null : userCatalog.getRevision());

        String root = sandboxProperties.getWorkspaceRoot();
        String markerPath = root + "/.workspace-config-revision";
        String current;
        try {
            io.agentscope.harness.agent.sandbox.ExecResult result = sandbox.exec(
                    io.agentscope.core.agent.RuntimeContext.empty(),
                    "cat " + shellQuote(markerPath) + " 2>/dev/null || true", 5);
            current = result.stdout() == null ? "" : result.stdout().trim();
        } catch (Exception e) {
            current = "";
        }
        if (marker.equals(current)) {
            return marker;
        }

        LinkedHashMap<String, WorkspaceConfigFileRow> effective = new LinkedHashMap<>();
        applyScope(effective, mapper.listFiles(
                agentName, agentScope.type().name(), agentScope.id()));
        if (userScope != null) {
            applyUserOverrides(effective, mapper.listFiles(
                    agentName, userScope.type().name(), userScope.id()));
        }
        if (!(sandbox instanceof SandboxFileTransfer transfer)) {
            throw new WorkspaceConfigException(
                    WorkspaceConfigException.Kind.UNAVAILABLE,
                    "当前 Sandbox 不支持文件传输，无法同步工作区配置: " + agentName);
        }
        try {
            for (WorkspaceConfigFileRow file : effective.values()) {
                String absolute = root + "/" + file.getLogicalPath();
                if (Boolean.TRUE.equals(file.getDeleted())) {
                    requireSandboxSuccess(
                            sandbox.exec(io.agentscope.core.agent.RuntimeContext.empty(),
                                    "rm -f -- " + shellQuote(absolute), 10),
                            "删除 Sandbox 配置 " + file.getLogicalPath());
                } else {
                    int slash = absolute.lastIndexOf('/');
                    if (slash > root.length()) {
                        requireSandboxSuccess(
                                sandbox.exec(io.agentscope.core.agent.RuntimeContext.empty(),
                                        "mkdir -p -- " + shellQuote(absolute.substring(0, slash)), 10),
                                "创建 Sandbox 配置目录 " + absolute.substring(0, slash));
                    }
                    transfer.uploadFile(absolute, store().get(file.getObjectKey()));
                }
            }
            requireSandboxSuccess(
                    sandbox.exec(io.agentscope.core.agent.RuntimeContext.empty(),
                            "mkdir -p " + shellQuote(root)
                                    + " && printf %s " + shellQuote(marker)
                                    + " > " + shellQuote(markerPath), 10),
                    "写入 Sandbox 配置 revision marker");
            return marker;
        } catch (Exception e) {
            throw new WorkspaceConfigException(
                    WorkspaceConfigException.Kind.UNAVAILABLE,
                    "同步工作区配置到 Sandbox 失败: " + agentName, e);
        }
    }

    /**
     * 把 Agent 在沙箱中修改的受管工作区文件同步回 Agent 级 TOS 配置仓库。
     *
     * <p>同步范围与工作区页面一致：{@code AGENTS.md}、{@code tools.json}、
     * {@code knowledge/}、{@code subagents/}、{@code skills/}。正文仍写到 TOS，
     * 当前版本与版本历史仍记在 MySQL；页面读取 TOS 配置，而不是某个沙箱。
     *
     * <p>同步策略：
     * <ul>
     *   <li>新增/修改的文件按 sha256 去重后写入新 revision；</li>
     *   <li>{@code knowledge/}、{@code subagents/} 内被删除的文件写 tombstone，
     *       但只在沙箱 marker 仍对应当前 revision 时执行，避免并发页面编辑被旧沙箱误删；</li>
     *   <li>根级文件 {@code AGENTS.md} / {@code tools.json} 只同步新增和修改，不自动删除；</li>
     *   <li>{@code skill_manage delete} 会把目录移到 {@code skills/.archive/<name>-<ts>/}，
     *       只有看到对应归档或技能仍在沙箱时才清理正式目录。</li>
     * </ul>
     */
    @Transactional
    public int syncFromSandbox(String agentName, Sandbox sandbox) {
        if (agentName == null || agentName.isBlank() || sandbox == null) {
            return 0;
        }
        requireAgent(agentName);
        if (!(sandbox instanceof SandboxFileTransfer transfer)) {
            return 0;
        }
        String workspaceRoot = sandboxProperties.getWorkspaceRoot();
        String command = sandboxSyncCommand(workspaceRoot);
        ExecResult result;
        try {
            result = sandbox.exec(RuntimeContext.empty(), command, 20);
        } catch (Exception e) {
            log.warn("[Workspace] 扫描沙箱工作区失败 agent={}: {}", agentName, e.getMessage());
            return 0;
        }
        if (result == null || !result.ok()) {
            log.warn("[Workspace] 扫描沙箱工作区失败 agent={} output={}",
                    agentName, result == null ? "null" : result.combinedOutput());
            return 0;
        }

        String stdout = result.stdout() == null ? "" : result.stdout();
        String marker = "";
        List<String> absoluteFiles = new ArrayList<>();
        for (String raw : stdout.split("\\R")) {
            String line = raw.trim();
            if (line.startsWith(SYNC_MARKER_PREFIX)) {
                marker = line.substring(SYNC_MARKER_PREFIX.length()).trim();
            } else if (!line.isEmpty()) {
                absoluteFiles.add(line);
            }
        }
        if (absoluteFiles.size() > MAX_SANDBOX_SYNC_FILES) {
            log.warn("[Workspace] 沙箱工作区文件过多，只同步前 {} 个 agent={} total={}",
                    MAX_SANDBOX_SYNC_FILES, agentName, absoluteFiles.size());
            absoluteFiles = new ArrayList<>(absoluteFiles.subList(0, MAX_SANDBOX_SYNC_FILES));
        }

        WorkspaceConfigCatalogRow catalog = mapper.findCatalog(agentName, "AGENT", agentName);
        long currentRevision = value(catalog == null ? null : catalog.getRevision());
        long markerRevision = parseMarkerRevision(marker);
        boolean allowDeletes = markerRevision >= 0 && currentRevision <= markerRevision;
        if (markerRevision >= 0 && currentRevision > markerRevision) {
            log.info("[Workspace] 检测到运行期间有页面配置变更 agent={} marker=a{} current=a{}，"
                            + "本轮跳过删除操作避免覆盖新配置",
                    agentName, markerRevision, currentRevision);
        }

        List<WorkspaceConfigFileRow> rows = mapper.listFiles(agentName, "AGENT", agentName);
        Map<String, WorkspaceConfigFileRow> active = new LinkedHashMap<>();
        for (WorkspaceConfigFileRow row : rows) {
            if (!Boolean.TRUE.equals(row.getDeleted())) {
                active.put(row.getLogicalPath(), row);
            }
        }

        String actor = agentActor(agentName);
        Set<String> present = new HashSet<>();
        Set<String> presentTopDirs = new HashSet<>();
        Set<String> liveSkills = new HashSet<>();
        Set<String> archivedSkills = new HashSet<>();
        int synced = 0;
        String prefix = workspaceRoot.endsWith("/") ? workspaceRoot : workspaceRoot + "/";
        for (String absolute : absoluteFiles) {
            if (!absolute.startsWith(prefix)) {
                continue;
            }
            String path = absolute.substring(prefix.length()).replace('\\', '/');
            try {
                path = pathGuard.validate(path);
                pathGuard.assertWritableFile(path);
                requirePathLength(path);
            } catch (WorkspacePathException e) {
                log.warn("[Workspace] 跳过非法工作区路径 agent={} path={}: {}",
                        agentName, path, e.getMessage());
                continue;
            }
            present.add(path);
            if (path.contains("/")) {
                presentTopDirs.add(path.substring(0, path.indexOf('/')));
            }
            if (path.startsWith("skills/")) {
                String rest = path.substring("skills/".length());
                String first = rest.contains("/")
                        ? rest.substring(0, rest.indexOf('/')) : rest;
                if (".archive".equals(first)) {
                    int slash = rest.indexOf('/');
                    if (slash >= 0 && slash + 1 < rest.length()) {
                        String archivedPart = rest.substring(slash + 1);
                        String archived = archivedPart.contains("/")
                                ? archivedPart.substring(0, archivedPart.indexOf('/')) : archivedPart;
                        archivedSkills.add(ARCHIVE_SUFFIX.matcher(archived).replaceFirst(""));
                    }
                } else if (!first.startsWith("_") && !first.startsWith(".")) {
                    liveSkills.add(first);
                }
            }

            try {
                byte[] bytes = transfer.downloadFile(absolute);
                if (bytes.length > maxConfigBytes()) {
                    log.warn("[Workspace] 跳过超大工作区文件 agent={} path={} bytes={}",
                            agentName, path, bytes.length);
                    continue;
                }
                String hash = sha256(bytes);
                WorkspaceConfigFileRow current = active.get(path);
                if (current != null && hash.equals(current.getSha256())) {
                    continue;
                }
                Long expectedVersion = current == null ? null : value(current.getEntityVersion());
                saveBytesInternal(
                        agentName, "AGENT", agentName, path, bytes, expectedVersion, actor,
                        "Agent 工作区变更自动同步", null);
                synced += 1;
            } catch (Exception e) {
                log.warn("[Workspace] 同步工作区文件失败 agent={} path={}: {}",
                        agentName, path, e.getMessage());
            }
        }

        for (Map.Entry<String, WorkspaceConfigFileRow> entry : active.entrySet()) {
            String path = entry.getKey();
            if (present.contains(path)) {
                continue;
            }
            if ("AGENTS.md".equals(path) || "tools.json".equals(path)) {
                continue;
            }
            boolean shouldDelete = false;
            if (path.startsWith("skills/")) {
                String rest = path.substring("skills/".length());
                if (!rest.startsWith("_") && !rest.startsWith(".")
                        && rest.contains("/")) {
                    String skillName = rest.substring(0, rest.indexOf('/'));
                    shouldDelete = liveSkills.contains(skillName)
                            || archivedSkills.contains(skillName);
                }
            } else if (allowDeletes
                    && (path.startsWith("knowledge/") || path.startsWith("subagents/"))) {
                String top = path.contains("/")
                        ? path.substring(0, path.indexOf('/')) : path;
                shouldDelete = presentTopDirs.contains(top);
            }
            if (!shouldDelete) {
                continue;
            }
            try {
                delete(agentName, "AGENT", agentName, path, actor);
                synced += 1;
            } catch (Exception e) {
                log.warn("[Workspace] 清理沙箱已删除工作区文件失败 agent={} path={}: {}",
                        agentName, path, e.getMessage());
            }
        }
        if (synced > 0) {
            log.info("[Workspace] Agent 工作区已同步到 TOS agent={} changed={}", agentName, synced);
        }
        return synced;
    }

    private String sandboxSyncCommand(String workspaceRoot) {
        StringBuilder command = new StringBuilder();
        String markerPath = workspaceRoot + "/.workspace-config-revision";
        command.append("printf '").append(SYNC_MARKER_PREFIX).append("%s\\n' \"$(cat ")
                .append(shellQuote(markerPath)).append(" 2>/dev/null || true)\"; ");
        for (String dir : pathGuard.managedRootDirs()) {
            String path = workspaceRoot + "/" + dir;
            command.append("if [ -d ").append(shellQuote(path)).append(" ]; then find ")
                    .append(shellQuote(path))
                    .append(" -type f -size -").append(maxConfigBytes() + 1L)
                    .append("c 2>/dev/null; fi; ");
        }
        for (String file : pathGuard.managedRootFiles()) {
            String path = workspaceRoot + "/" + file;
            command.append("if [ -f ").append(shellQuote(path))
                    .append(" ]; then printf '%s\\n' ").append(shellQuote(path))
                    .append("; fi; ");
        }
        return command.toString();
    }

    private static long parseMarkerRevision(String marker) {
        if (marker == null || marker.isBlank()) {
            return -1;
        }
        var matcher = AGENT_REVISION.matcher(marker.trim());
        if (!matcher.matches()) {
            return -1;
        }
        try {
            return Long.parseLong(matcher.group(1));
        } catch (NumberFormatException e) {
            return -1;
        }
    }

    private static void requireSandboxSuccess(
            io.agentscope.harness.agent.sandbox.ExecResult result, String operation) {
        if (result == null || !result.ok()) {
            String detail = result == null ? "无执行结果" : result.combinedOutput();
            throw new WorkspaceConfigException(
                    WorkspaceConfigException.Kind.UNAVAILABLE,
                    operation + "失败: " + (detail == null || detail.isBlank() ? "未知错误" : detail));
        }
    }

    private WorkspaceConfigViews.MigrationResult migrateLocal(
            String agentName, boolean dryRun, String actor) {
        AgentWorkspaceEntity workspace = agentWorkspaceMapper.selectById(agentName);
        String relative = workspace == null || workspace.getWorkspacePath() == null
                || workspace.getWorkspacePath().isBlank()
                ? "harness/" + agentName : workspace.getWorkspacePath().trim();
        Path root = Path.of(platformProperties.getWorkspaceRoot(), relative).normalize();
        if (!Files.isDirectory(root)) {
            throw new WorkspaceConfigException(
                    WorkspaceConfigException.Kind.NOT_FOUND, "本地工作区不存在: " + root);
        }

        List<Path> candidates;
        try (Stream<Path> walk = Files.walk(root)) {
            candidates = walk.filter(Files::isRegularFile)
                    .filter(path -> importable(root.relativize(path).toString().replace('\\', '/')))
                    .toList();
        } catch (IOException e) {
            throw new WorkspaceConfigException(
                    WorkspaceConfigException.Kind.UNAVAILABLE, "扫描本地工作区失败", e);
        }
        List<WorkspaceConfigViews.MigrationItem> items = new ArrayList<>();
        List<String> warnings = new ArrayList<>();
        int imported = 0;
        int skipped = 0;
        for (Path candidate : candidates) {
            String path = root.relativize(candidate).toString().replace('\\', '/');
            try {
                byte[] bytes = Files.readAllBytes(candidate);
                if (bytes.length > maxConfigBytes()) {
                    skipped++;
                    warnings.add("跳过超过在线编辑上限的文件: " + path);
                    continue;
                }
                if (!dryRun) {
                    saveInternal(agentName, "AGENT", agentName, path,
                            new String(bytes, StandardCharsets.UTF_8), null, actor,
                            "迁移本地模板", null);
                }
                imported++;
                items.add(new WorkspaceConfigViews.MigrationItem(
                        "AGENT", agentName, path, bytes.length, "IMPORT"));
            } catch (Exception e) {
                skipped++;
                warnings.add(path + ": " + e.getMessage());
            }
        }
        return new WorkspaceConfigViews.MigrationResult(
                "LOCAL", dryRun, imported, skipped, items, warnings);
    }

    private long nextRevision(String agentName, Scope scope, long now) {
        mapper.ensureCatalog(agentName, scope.type().name(), scope.id(), now);
        WorkspaceConfigCatalogRow catalog = mapper.selectCatalogForUpdate(
                agentName, scope.type().name(), scope.id());
        if (catalog == null) {
            throw new WorkspaceConfigException(
                    WorkspaceConfigException.Kind.UNAVAILABLE, "无法初始化工作区配置目录");
        }
        mapper.bumpRevision(agentName, scope.type().name(), scope.id(), now);
        return value(catalog.getRevision()) + 1;
    }

    private void insertVersion(
            WorkspaceConfigFileRow file, String action, String changeNote, String actor, long now) {
        WorkspaceConfigVersionRow version = new WorkspaceConfigVersionRow();
        version.setVersionId(UUID.randomUUID().toString());
        version.setAgentName(file.getAgentName());
        version.setScopeType(file.getScopeType());
        version.setScopeId(file.getScopeId());
        version.setLogicalPath(file.getLogicalPath());
        version.setRevision(file.getRevision());
        version.setEntityVersion(file.getEntityVersion());
        version.setAction(action);
        version.setObjectKey(file.getObjectKey());
        version.setEtag(file.getEtag());
        version.setSha256(file.getSha256());
        version.setSizeBytes(value(file.getSizeBytes()));
        version.setChangeNote(changeNote);
        version.setCreatedBy(actor);
        version.setCreatedAtMs(now);
        mapper.insertVersion(version);
    }

    private void applyScope(
            LinkedHashMap<String, WorkspaceConfigFileRow> target,
            List<WorkspaceConfigFileRow> files) {
        files.forEach(file -> target.put(file.getLogicalPath(), file));
    }

    private void applyUserOverrides(
            LinkedHashMap<String, WorkspaceConfigFileRow> target,
            List<WorkspaceConfigFileRow> files) {
        for (WorkspaceConfigFileRow file : files) {
            if (Boolean.TRUE.equals(file.getDeleted())) {
                WorkspaceConfigFileRow base = target.get(file.getLogicalPath());
                if (base == null || Boolean.TRUE.equals(base.getDeleted())) {
                    // 没有 Agent 基线可回落时必须保留 tombstone，否则 Sandbox 中的旧用户文件不会被删。
                    target.put(file.getLogicalPath(), file);
                }
            } else {
                target.put(file.getLogicalPath(), file);
            }
        }
    }

    private WorkspaceObjectStore store() {
        WorkspaceObjectStore store = objectStoreProvider.getIfAvailable();
        if (store == null) {
            throw new WorkspaceConfigException(
                    WorkspaceConfigException.Kind.UNAVAILABLE,
                    "工作区配置 TOS 未启用；请开启 agent-platform.sandbox 并配置 TOS");
        }
        return store;
    }

    private void requireAgent(String agentName) {
        if (agentName == null || agentName.isBlank()) {
            throw new WorkspaceConfigException(
                    WorkspaceConfigException.Kind.INVALID, "agentName 不能为空");
        }
        if (agentWorkspaceMapper.selectById(agentName.trim()) == null) {
            throw new WorkspaceConfigException(
                    WorkspaceConfigException.Kind.NOT_FOUND, "HARNESS agent 不存在: " + agentName);
        }
    }

    private Scope scope(String agentName, String rawType, String rawId) {
        WorkspaceConfigScope type = WorkspaceConfigScope.parseOrDefault(rawType);
        String id = rawId == null || rawId.isBlank()
                ? (type == WorkspaceConfigScope.AGENT ? agentName : null)
                : rawId.trim();
        if (type == WorkspaceConfigScope.AGENT) {
            if (!agentName.equals(id)) {
                throw new WorkspaceConfigException(
                        WorkspaceConfigException.Kind.INVALID, "AGENT 范围的 scopeId 必须等于 agentName");
            }
        } else if (id == null || !USER_ID.matcher(id).matches()) {
            throw new WorkspaceConfigException(
                    WorkspaceConfigException.Kind.INVALID, "USER 范围必须提供合法 userId");
        }
        return new Scope(type, id);
    }

    private String normalizeDirectory(String rawPath) {
        if (rawPath == null || rawPath.isBlank() || "/".equals(rawPath.trim())) {
            return "";
        }
        String path = pathGuard.validate(rawPath);
        requirePathLength(path);
        return path;
    }

    private String normalizeFile(String rawPath) {
        if (rawPath == null || rawPath.isBlank()) {
            throw new WorkspaceConfigException(
                    WorkspaceConfigException.Kind.INVALID, "path 不能为空");
        }
        return pathGuard.validate(rawPath);
    }

    private void requirePathLength(String path) {
        int maxChars = runtimeProperties.getWorkspace().getConfigPathChars();
        if (path.length() > maxChars) {
            throw new WorkspaceConfigException(
                    WorkspaceConfigException.Kind.INVALID,
                    "配置文件逻辑路径不能超过 " + maxChars + " 个字符");
        }
    }

    private static String childPath(String dir, String logicalPath) {
        if (dir.isEmpty()) {
            return logicalPath;
        }
        if (logicalPath.equals(dir)) {
            return "";
        }
        return logicalPath.startsWith(dir + "/")
                ? logicalPath.substring(dir.length() + 1) : null;
    }

    private String objectKey(String agentName, Scope scope, long revision, String path) {
        String prefix = sandboxProperties.getSnapshot().getTos().getWorkspaceConfigPrefix();
        String normalized = prefix == null || prefix.isBlank()
                ? "md-agent-platform/workspace-config" : prefix.trim();
        while (normalized.startsWith("/")) {
            normalized = normalized.substring(1);
        }
        if (!normalized.endsWith("/")) {
            normalized += "/";
        }
        String encodedPath = Base64.getUrlEncoder().withoutPadding()
                .encodeToString(path.getBytes(StandardCharsets.UTF_8));
        return normalized + "v1/agents/" + safeSegment(agentName)
                + "/scopes/" + scope.type().name().toLowerCase(Locale.ROOT) + "/"
                + safeSegment(scope.id()) + "/revisions/" + revision + "/" + encodedPath;
    }

    private static String safeSegment(String value) {
        if (value != null && value.matches("[A-Za-z0-9._-]{1,120}")) {
            return value;
        }
        return sha256(String.valueOf(value).getBytes(StandardCharsets.UTF_8));
    }

    private String versionContent(WorkspaceConfigVersionRow version) {
        if (version.getObjectKey() == null) {
            return "";
        }
        return new String(store().get(version.getObjectKey()), StandardCharsets.UTF_8);
    }

    private static DiffResult lineDiff(String from, String to, int maxDiffLines) {
        List<String> left = List.of(from.split("\\R", -1));
        List<String> right = List.of(to.split("\\R", -1));
        if (left.size() > maxDiffLines || right.size() > maxDiffLines) {
            return new DiffResult(0, 0, List.of("文件行数过多，未生成逐行 diff"));
        }
        int[][] lcs = new int[left.size() + 1][right.size() + 1];
        for (int i = left.size() - 1; i >= 0; i--) {
            for (int j = right.size() - 1; j >= 0; j--) {
                lcs[i][j] = left.get(i).equals(right.get(j))
                        ? lcs[i + 1][j + 1] + 1
                        : Math.max(lcs[i + 1][j], lcs[i][j + 1]);
            }
        }
        List<String> lines = new ArrayList<>();
        int i = 0;
        int j = 0;
        int added = 0;
        int removed = 0;
        while (i < left.size() || j < right.size()) {
            if (i < left.size() && j < right.size() && left.get(i).equals(right.get(j))) {
                lines.add(" " + left.get(i));
                i++;
                j++;
            } else if (j < right.size()
                    && (i >= left.size() || lcs[i][j + 1] >= lcs[i + 1][j])) {
                lines.add("+" + right.get(j++));
                added++;
            } else {
                lines.add("-" + left.get(i++));
                removed++;
            }
        }
        return new DiffResult(added, removed, lines);
    }

    private static boolean importable(String path) {
        if (path == null || path.isBlank() || path.contains("/")) {
            return path != null && List.of("subagents", "knowledge", "skills").stream()
                    .anyMatch(prefix -> path.startsWith(prefix + "/"));
        }
        String lower = path.toLowerCase(Locale.ROOT);
        return TEXT_EXTENSIONS.stream().anyMatch(lower::endsWith);
    }

    private static String actor(String operator) {
        return operator == null || operator.isBlank() ? "console" : operator.trim();
    }

    private static String agentActor(String agentName) {
        String raw = "agent:" + (agentName == null ? "" : agentName.trim());
        if (raw.length() <= 120) {
            return raw;
        }
        return "agent:" + sha256(raw.getBytes(StandardCharsets.UTF_8)).substring(0, 32);
    }

    private static long value(Long value) {
        return value == null ? 0L : value;
    }

    private static WorkspaceConfigException conflict(String path) {
        return new WorkspaceConfigException(
                WorkspaceConfigException.Kind.CONFLICT,
                "配置文件已被其他操作修改，请刷新后重试: " + path);
    }

    private static String contentType(String path) {
        String lower = path.toLowerCase(Locale.ROOT);
        if (lower.endsWith(".md")) {
            return "text/markdown; charset=utf-8";
        }
        if (lower.endsWith(".json")) {
            return "application/json; charset=utf-8";
        }
        if (lower.endsWith(".yaml") || lower.endsWith(".yml")) {
            return "application/yaml; charset=utf-8";
        }
        return "text/plain; charset=utf-8";
    }

    private static String sha256(byte[] bytes) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes));
        } catch (Exception e) {
            throw new IllegalStateException("SHA-256 不可用", e);
        }
    }

    private static String shellQuote(String value) {
        return "'" + value.replace("'", "'\\''") + "'";
    }

    private int maxConfigBytes() {
        return runtimeProperties.getWorkspace().getConfigReadBytes();
    }

    private record Scope(WorkspaceConfigScope type, String id) {
    }

    private record DiffResult(int added, int removed, List<String> lines) {
    }
}

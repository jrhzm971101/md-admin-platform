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
import com.md.agentplatform.server.config.SandboxProperties;
import com.md.agentplatform.server.controlplane.store.mapper.AgentWorkspaceMapper;
import io.agentscope.harness.agent.filesystem.remote.store.BaseStore;
import io.agentscope.harness.agent.filesystem.remote.store.StoreItem;
import io.agentscope.harness.agent.sandbox.SandboxFileTransfer;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import javax.sql.DataSource;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.Base64;
import java.util.Comparator;
import java.util.HashMap;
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

    public static final String EFFECTIVE_AT_NEXT_CALL = "NEXT_AGENT_CALL";
    private static final int MAX_READ_BYTES = 2 * 1024 * 1024;
    private static final int MAX_DIFF_LINES = 4_000;
    private static final int MAX_CONFIG_PATH_CHARS = 384;
    private static final Pattern USER_ID = Pattern.compile("[A-Za-z0-9_\\-]{1,64}");
    private static final Set<String> TEXT_EXTENSIONS = Set.of(
            ".md", ".txt", ".json", ".yaml", ".yml", ".xml", ".csv", ".properties");

    private final WorkspaceConfigMapper mapper;
    private final AgentWorkspaceMapper agentWorkspaceMapper;
    private final WorkspacePathGuard pathGuard;
    private final AgentPlatformProperties platformProperties;
    private final SandboxProperties sandboxProperties;
    private final ObjectProvider<WorkspaceObjectStore> objectStoreProvider;
    private final BaseStore legacyWorkspaceStore;
    private final JdbcTemplate legacyWorkspaceJdbc;

    public WorkspaceConfigService(
            WorkspaceConfigMapper mapper,
            AgentWorkspaceMapper agentWorkspaceMapper,
            WorkspacePathGuard pathGuard,
            AgentPlatformProperties platformProperties,
            SandboxProperties sandboxProperties,
            ObjectProvider<WorkspaceObjectStore> objectStoreProvider,
            @Qualifier("workspaceKvStore") BaseStore legacyWorkspaceStore,
            @Qualifier("workspaceKvDataSource") DataSource legacyWorkspaceDataSource) {
        this.mapper = mapper;
        this.agentWorkspaceMapper = agentWorkspaceMapper;
        this.pathGuard = pathGuard;
        this.platformProperties = platformProperties;
        this.sandboxProperties = sandboxProperties;
        this.objectStoreProvider = objectStoreProvider;
        this.legacyWorkspaceStore = legacyWorkspaceStore;
        this.legacyWorkspaceJdbc = new JdbcTemplate(legacyWorkspaceDataSource);
    }

    public List<WorkspaceConfigViews.AgentRow> listAgents() {
        return toAgentRows(agentWorkspaceMapper.selectList(
                Wrappers.<AgentWorkspaceEntity>lambdaQuery()
                        .orderByAsc(AgentWorkspaceEntity::getAgentName)));
    }

    public PageResult<WorkspaceConfigViews.AgentRow> listAgentsPage(
            String keyword, int page, int size,
            String username, Set<String> grantedAgentNames, boolean superAdmin) {
        PageQuery pageQuery = PageQuery.of(page, size);
        var query = Wrappers.<AgentWorkspaceEntity>lambdaQuery()
                .like(keyword != null && !keyword.isBlank(),
                        AgentWorkspaceEntity::getAgentName, keyword == null ? null : keyword.trim());
        if (!superAdmin) {
            query.and(wrapper -> {
                boolean hasOwner = username != null && !username.isBlank();
                if (hasOwner) {
                    wrapper.apply(
                            "agent_name IN (SELECT agent_name FROM md_agent WHERE created_by = {0})",
                            username);
                }
                if (grantedAgentNames != null && !grantedAgentNames.isEmpty()) {
                    if (hasOwner) {
                        wrapper.or();
                    }
                    wrapper.in(AgentWorkspaceEntity::getAgentName, grantedAgentNames);
                }
                if (!hasOwner && (grantedAgentNames == null || grantedAgentNames.isEmpty())) {
                    wrapper.apply("1 = 0");
                }
            });
        }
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
                            row == null ? null : row.getUpdatedAtMs());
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
        if (value(file.getSizeBytes()) > MAX_READ_BYTES) {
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
        requireAgent(agentName);
        Scope scope = scope(agentName, scopeType, scopeId);
        String path = normalizeFile(rawPath);
        pathGuard.assertWritableFile(path);
        if (content == null) {
            throw new WorkspaceConfigException(
                    WorkspaceConfigException.Kind.INVALID, "文件内容不能为 null");
        }
        byte[] bytes = content.getBytes(StandardCharsets.UTF_8);
        if (bytes.length > MAX_READ_BYTES) {
            throw new WorkspaceConfigException(
                    WorkspaceConfigException.Kind.INVALID, "配置文件超过 2 MiB 上限");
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
        int size = Math.max(1, Math.min(limit <= 0 ? 50 : limit, 200));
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
        DiffResult diff = lineDiff(fromContent, toContent);
        return new WorkspaceConfigViews.DiffView(
                path, fromVersionId, toVersionId, fromContent, toContent,
                diff.added(), diff.removed(), diff.lines());
    }

    /** 把配置迁移到 TOS 仓库。LOCAL 读取宿主机模板；MYSQL_KV 读取旧 REMOTE 命名空间。 */
    @Transactional
    public WorkspaceConfigViews.MigrationResult migrate(
            String agentName, String source, boolean dryRun, String operator) {
        requireAgent(agentName);
        String normalizedSource = source == null ? "LOCAL" : source.trim().toUpperCase(Locale.ROOT);
        return switch (normalizedSource) {
            case "LOCAL" -> migrateLocal(agentName, dryRun, actor(operator));
            case "MYSQL_KV", "REMOTE" -> migrateLegacyKv(agentName, dryRun, actor(operator));
            default -> throw new WorkspaceConfigException(
                    WorkspaceConfigException.Kind.INVALID, "未知迁移来源: " + source);
        };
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
                if (bytes.length > MAX_READ_BYTES) {
                    skipped++;
                    warnings.add("跳过超过 2 MiB 的文件: " + path);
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

    private WorkspaceConfigViews.MigrationResult migrateLegacyKv(
            String agentName, boolean dryRun, String actor) {
        List<Map<String, Object>> rows = legacyWorkspaceJdbc.queryForList(
                "SELECT namespace_path, item_key FROM agentscope_store ORDER BY namespace_path, item_key");
        List<WorkspaceConfigViews.MigrationItem> items = new ArrayList<>();
        List<String> warnings = new ArrayList<>();
        int imported = 0;
        int skipped = 0;
        String marker = "agents\u001f" + agentName + "\u001fusers\u001f";
        for (Map<String, Object> row : rows) {
            String namespace = String.valueOf(row.get("namespace_path"));
            String itemKey = String.valueOf(row.get("item_key"));
            if (!namespace.startsWith(marker)) {
                continue;
            }
            List<String> parts = namespaceParts(namespace);
            if (parts.size() < 5 || !"agents".equals(parts.get(0))
                    || !agentName.equals(parts.get(1)) || !"users".equals(parts.get(2))) {
                continue;
            }
            String userId = parts.get(3);
            String route = parts.get(4);
            String logical = legacyLogicalPath(route, itemKey);
            if (logical == null || !importable(logical)) {
                continue;
            }
            try {
                StoreItem item = legacyWorkspaceStore.get(parts, itemKey);
                byte[] bytes = legacyContent(item);
                if (bytes == null || bytes.length > MAX_READ_BYTES) {
                    skipped++;
                    warnings.add("跳过无法读取或超过上限的旧对象: " + namespace + " / " + itemKey);
                    continue;
                }
                if (!dryRun) {
                    String existingPath = logical;
                    WorkspaceConfigFileRow current = mapper.findFile(
                            agentName, "USER", userId, existingPath);
                    Long expected = current == null || Boolean.TRUE.equals(current.getDeleted())
                            ? null : current.getEntityVersion();
                    saveInternal(agentName, "USER", userId, logical,
                            new String(bytes, StandardCharsets.UTF_8), expected, actor,
                            "迁移旧 MySQL workspace KV", null);
                }
                imported++;
                items.add(new WorkspaceConfigViews.MigrationItem(
                        "USER", userId, logical, bytes.length, "IMPORT"));
            } catch (Exception e) {
                skipped++;
                warnings.add(namespace + " / " + itemKey + ": " + e.getMessage());
            }
        }
        return new WorkspaceConfigViews.MigrationResult(
                "MYSQL_KV", dryRun, imported, skipped, items, warnings);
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

    private static void requirePathLength(String path) {
        if (path.length() > MAX_CONFIG_PATH_CHARS) {
            throw new WorkspaceConfigException(
                    WorkspaceConfigException.Kind.INVALID,
                    "配置文件逻辑路径不能超过 " + MAX_CONFIG_PATH_CHARS + " 个字符");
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

    private static DiffResult lineDiff(String from, String to) {
        List<String> left = List.of(from.split("\\R", -1));
        List<String> right = List.of(to.split("\\R", -1));
        if (left.size() > MAX_DIFF_LINES || right.size() > MAX_DIFF_LINES) {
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

    private static byte[] legacyContent(StoreItem item) {
        if (item == null || item.value() == null) {
            return null;
        }
        Object content = item.value().get("content");
        if (content == null) {
            return null;
        }
        String text = String.valueOf(content);
        String encoding = String.valueOf(item.value().getOrDefault("encoding", "utf-8"));
        return "base64".equalsIgnoreCase(encoding)
                ? Base64.getMimeDecoder().decode(text)
                : text.getBytes(StandardCharsets.UTF_8);
    }

    private static List<String> namespaceParts(String namespace) {
        List<String> result = new ArrayList<>();
        for (String part : namespace.split("\u001f")) {
            if (!part.isBlank()) {
                result.add(part);
            }
        }
        return result;
    }

    private static String legacyLogicalPath(String route, String itemKey) {
        String key = itemKey == null ? "" : itemKey;
        while (key.startsWith("/")) {
            key = key.substring(1);
        }
        return switch (route) {
            case "root" -> key;
            case "subagents", "knowledge" -> route + "/" + key;
            default -> null;
        };
    }

    private static boolean importable(String path) {
        if (path == null || path.isBlank() || path.contains("/")) {
            return path != null && List.of("subagents", "knowledge").stream()
                    .anyMatch(prefix -> path.startsWith(prefix + "/"));
        }
        String lower = path.toLowerCase(Locale.ROOT);
        return TEXT_EXTENSIONS.stream().anyMatch(lower::endsWith);
    }

    private static String actor(String operator) {
        return operator == null || operator.isBlank() ? "console" : operator.trim();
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

    private record Scope(WorkspaceConfigScope type, String id) {
    }

    private record DiffResult(int added, int removed, List<String> lines) {
    }
}

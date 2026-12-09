package com.md.agentplatform.server.workspace;

import com.md.agentplatform.model.workspace.response.WorkspaceViews;

import com.md.agentplatform.server.agent.AgentManager;
import com.md.agentplatform.model.agent.entity.AgentWorkspaceEntity;
import com.md.agentplatform.server.config.PlatformRuntimeProperties;
import com.md.agentplatform.server.controlplane.store.mapper.AgentWorkspaceMapper;
import io.agentscope.core.agent.Agent;
import io.agentscope.harness.agent.HarnessAgent;
import io.agentscope.harness.agent.workspace.WorkspaceManager;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.nio.file.attribute.BasicFileAttributes;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.regex.Pattern;
import java.util.stream.Stream;

/**
 * 工作区管理面：列出有工作区的 agent、浏览目录、读写文件、删除。
 *
 * <h2>一、本机模式直接操作宿主机目录</h2>
 * Sandbox 模式由独立运行态接口读取 TOS 会话快照。本类只处理未启用 Sandbox 的本地工作区，
 * 物理布局为 {@code <agent workspace>/<userId>/}，因此直接使用 {@code java.nio.file}。
 *
 * <h2>二、安全边界放在 {@link WorkspacePathGuard}，不在本类</h2>
 * 本类每个入口都先过 Guard：读走 {@code assertVisible}（可写 ∪ 只读），写和删走 {@code assertManaged}
 * （只有可写）。本地根目录的父级包含项目文件，不校验就可能让页面越过 Agent workspace。
 *
 * <h2>三、写语义</h2>
 * 页面保存统一采用覆盖写，内容直接落到宿主机文件。
 */
@Service
public class WorkspaceAdminService {

    private static final Logger log = LoggerFactory.getLogger(WorkspaceAdminService.class);

    /** userId 会直接成为宿主机目录段，因此入口必须限制字符集。 */
    private static final Pattern USER_ID = Pattern.compile("[A-Za-z0-9_\\-]{1,64}");

    /** 目录在前，其余按名字不区分大小写 —— 与文件管理器的习惯一致。 */
    private static final Comparator<WorkspaceViews.EntryRow> ENTRY_ORDER =
            Comparator.comparing((WorkspaceViews.EntryRow row) -> !row.directory())
                    .thenComparing(WorkspaceViews.EntryRow::name, String.CASE_INSENSITIVE_ORDER);

    private final AgentManager agentManager;
    private final AgentWorkspaceMapper workspaceMapper;
    private final WorkspaceUserMapper userMapper;
    private final WorkspacePathGuard guard;
    private final PlatformRuntimeProperties runtimeProperties;

    public WorkspaceAdminService(AgentManager agentManager, AgentWorkspaceMapper workspaceMapper,
                                 WorkspaceUserMapper userMapper, WorkspacePathGuard guard,
                                 PlatformRuntimeProperties runtimeProperties) {
        this.agentManager = agentManager;
        this.workspaceMapper = workspaceMapper;
        this.userMapper = userMapper;
        this.guard = guard;
        this.runtimeProperties = runtimeProperties;
    }

    // ==================== 列表 ====================

    /**
     * 列出所有有工作区的 agent（即已装配的 HARNESS 实例）。
     *
     * <p>用 {@code snapshot()} 而不是 {@code listAll()}：前者保留名字，页面按名字下钻，
     * 而 name 一旦靠 {@code Agent#getName()} 反推，就会出现"路由名字"与"agent 自报名"两套来源。
     */
    public List<WorkspaceViews.AgentRow> listAgents() {
        List<WorkspaceViews.AgentRow> rows = new ArrayList<>();
        for (Map.Entry<String, Agent> entry : agentManager.snapshot().entrySet()) {
            if (!(entry.getValue() instanceof HarnessAgent harness)) {
                continue; // REACT 没有工作区概念
            }
            WorkspaceManager manager = harness.getWorkspaceManager();
            AgentWorkspaceEntity meta = workspaceMapper.selectById(entry.getKey());
            rows.add(new WorkspaceViews.AgentRow(
                    entry.getKey(),
                    meta != null ? meta.getFsBackend() : null,
                    manager != null && manager.getWorkspace() != null
                            ? manager.getWorkspace().toAbsolutePath().toString()
                            : null,
                    manager != null && manager.getFilesystem() != null
                            ? manager.getFilesystem().getClass().getSimpleName()
                            : null));
        }
        rows.sort(Comparator.comparing(WorkspaceViews.AgentRow::agentName));
        return rows;
    }

    // ==================== 浏览 ====================

    /**
     * 列出目录。
     *
     * <p>根目录（{@code path} 为空或 {@code /}）走白名单探测而不是 {@code ls("/")}：
     * 本地框架可能把不同运行态目录分散在多个层级，根目录不能只靠 {@code ls("/")}
     * 来发现，因此仍由白名单驱动。
     */
    /**
     * 「隔离维度」下拉框的候选值：这个 agent 被哪些身份用过。
     *
     * <p>先过 {@link #harnessOf}，理由与其它入口一致 —— 只有 HARNESS 有工作区，
     * 对一个 REACT agent 列出"用过它的身份"是给不存在的下拉框准备选项。
     *
     * <p>候选值要再过一遍 {@link #USER_ID} 白名单：这个名单最终会作为 {@code userId}
     * 从页面传回 {@link #listDir} 之类的入口，那里是第一道校验。若这里放行了不合规的值，
     * 用户在下拉框里选中它就是一个 400 —— 与其让人以为"这个用户的工作区坏了"，
     * 不如从一开始就不把它列出来。
     *
     * <p>过滤掉的数量只记 debug：它是历史数据的形状问题，不是需要每次都喊出来的异常。
     */
    public List<WorkspaceViews.UserRow> listUsers(String agentName) {
        /*
         * harnessOf 只当闸门用，返回值不参与查询：run 表里的 agent_name 是**装配名**
         * （也就是页面上传进来的这个名字），而 Agent#getName() 是 agent 自报名 —— 两者
         * 不保证一致，用后者去查会查不到任何东西，且现象只是"下拉框空着"。
         * 同一取舍见本类 listAgents()：那一份名单也从注册表拿，不从 Agent 反推。
         */
        harnessOf(agentName);
        List<WorkspaceViews.UserRow> rows = new ArrayList<>();
        int skipped = 0;
        for (WorkspaceUserRow row : userMapper.listUsers(agentName)) {
            String uid = row.getUserId();
            if (uid == null || !USER_ID.matcher(uid).matches()) {
                skipped++;
                continue;
            }
            rows.add(new WorkspaceViews.UserRow(uid, row.getRuns(), row.getLastMs()));
        }
        if (skipped > 0) {
            log.debug("[Workspace] {} 有 {} 个隔离维度不符合 userId 白名单，已从下拉框中略过", agentName, skipped);
        }
        return rows;
    }
    public WorkspaceViews.DirView listDir(String agentName, String userId, String rawPath) {
        HarnessAgent harness = harnessOf(agentName);
        String uid = normalizeUserId(userId);
        Path root = workspaceRootOf(harness, uid);

        String rel = normalizeDirPath(rawPath);
        List<WorkspaceViews.EntryRow> entries =
                rel.isEmpty() ? listRootEntries(root) : listSubEntries(root, rel);
        return new WorkspaceViews.DirView(agentName, uid, rel, entries);
    }

    private List<WorkspaceViews.EntryRow> listRootEntries(Path root) {
        List<WorkspaceViews.EntryRow> rows = new ArrayList<>();
        // 根级文件：只报存在性。size 留 0 而不是先 read 一遍 —— 那是为了显示一个数字
        // 把 AGENTS.md 整份读进内存，代价与收益不成比例；页面把 0 显示成 "-"。
        for (String file : guard.visibleRootFiles()) {
            if (isRegularFile(root.resolve(file))) {
                rows.add(new WorkspaceViews.EntryRow(
                        file, file, false, 0L, "", guard.isManaged(file)));
            }
        }
        for (String dir : guard.visibleRootDirs()) {
            if (Files.isDirectory(root.resolve(dir), LinkOption.NOFOLLOW_LINKS)) {
                rows.add(new WorkspaceViews.EntryRow(dir, dir, true, 0L, "",
                        guard.isManaged(dir)));
            }
        }
        rows.sort(ENTRY_ORDER);
        return rows;
    }

    private List<WorkspaceViews.EntryRow> listSubEntries(Path root, String rel) {
        guard.assertVisible(rel);
        Path dir = guard.resolve(root, rel);
        if (!Files.isDirectory(dir, LinkOption.NOFOLLOW_LINKS)) {
            throw new WorkspaceAdminException("列目录失败: " + rel + "（目录不存在）");
        }
        List<WorkspaceViews.EntryRow> rows = new ArrayList<>();
        try (Stream<Path> children = Files.list(dir)) {
            for (Path child : children.toList()) {
                if (Files.isSymbolicLink(child)) {
                    continue;
                }
                String name = child.getFileName().toString();
                String childRel = rel + "/" + name;
                // 根下必然混着 code/、.index/ 这类不该看的东西。跳过，而不是让整页失败。
                if (!guard.isVisible(childRel)) {
                    continue;
                }
                BasicFileAttributes attrs = Files.readAttributes(
                        child, BasicFileAttributes.class, LinkOption.NOFOLLOW_LINKS);
                rows.add(new WorkspaceViews.EntryRow(
                        name,
                        childRel,
                        attrs.isDirectory(),
                        attrs.isRegularFile() ? attrs.size() : 0L,
                        attrs.lastModifiedTime().toInstant().toString(),
                        guard.isManaged(childRel)));
            }
        } catch (IOException e) {
            throw new WorkspaceAdminException("列目录失败: " + rel + "（" + e.getMessage() + "）");
        }
        rows.sort(ENTRY_ORDER);
        return rows;
    }

    /**
     * 读文件内容。
     *
     * <p>{@code limit=0} 是框架的"不限行数"约定（见官方 skill 仓库读全文的用法）。
     * 超出配置上限时截断并把 {@code truncated} 置位 ——
     * 静默截断会让用户照着一份残缺内容做判断，那比报错更糟。
     */
    public WorkspaceViews.FileView readFile(String agentName, String userId, String rawPath) {
        HarnessAgent harness = harnessOf(agentName);
        String uid = normalizeUserId(userId);
        String rel = guard.validate(rawPath);
        guard.assertVisible(rel);
        Path file = guard.resolve(workspaceRootOf(harness, uid), rel);
        if (!isRegularFile(file)) {
            throw new WorkspaceAdminException("读取失败: " + rel + "（文件不存在）", true);
        }
        String content;
        try {
            content = Files.readString(file, StandardCharsets.UTF_8);
        } catch (IOException e) {
            throw new WorkspaceAdminException("读取失败: " + rel + "（" + e.getMessage() + "）");
        }
        int maxReadChars = runtimeProperties.getWorkspace().getAdminReadChars();
        boolean truncated = content.length() > maxReadChars;
        if (truncated) {
            content = content.substring(0, maxReadChars);
        }
        return new WorkspaceViews.FileView(agentName, uid, rel, content,
                content.length(), guard.isManaged(rel), truncated);
    }

    // ==================== 写入 ====================

    /** 覆盖写（没有则创建）。返回最终的相对路径，页面据此刷新并定位到该文件。 */
    public String writeFile(String agentName, String userId, String rawPath, String content) {
        HarnessAgent harness = harnessOf(agentName);
        String uid = normalizeUserId(userId);
        String rel = guard.validate(rawPath);
        // 写要额外挡掉「裸的目录名」（subagents / knowledge）：那一档对列目录、删空目录是必需的。
        guard.assertWritableFile(rel);
        if (content == null) {
            throw new WorkspaceAdminException("内容不能为 null；要清空请传空字符串");
        }
        int maxWriteChars = runtimeProperties.getWorkspace().getAdminWriteChars();
        if (content.length() > maxWriteChars) {
            throw new WorkspaceAdminException(
                    "内容过长（" + content.length() + " 字符，上限 " + maxWriteChars + "）");
        }
        Path target = guard.resolve(workspaceRootOf(harness, uid), rel);
        if (Files.isSymbolicLink(target)) {
            throw new WorkspaceAdminException("不允许写入符号链接: " + rel);
        }
        try {
            Path parent = target.getParent();
            if (parent != null) {
                Files.createDirectories(parent);
            }
            Files.writeString(target, content, StandardCharsets.UTF_8,
                    StandardOpenOption.CREATE,
                    StandardOpenOption.TRUNCATE_EXISTING,
                    StandardOpenOption.WRITE);
        } catch (IOException e) {
            throw new WorkspaceAdminException("写入失败: " + rel + "（" + e.getMessage() + "）");
        }
        log.info("[Workspace] 写入 {} / {} / {}（{} 字符）", agentName, uid, rel, content.length());
        return rel;
    }

    // ==================== 删除 ====================

    /**
     * 删除一个文件，或一个<b>空</b>目录。
     *
     * <p>目录只允许空目录：框架的 {@code delete} 对目录是递归语义，一次误点就能带走整个
     * {@code knowledge/}。工作区文件没有回收站，这种操作不能提供"顺手"的入口。
     */
    public WorkspaceViews.DeleteResult delete(String agentName, String userId, String rawPath) {
        HarnessAgent harness = harnessOf(agentName);
        String uid = normalizeUserId(userId);
        String rel = guard.validate(rawPath);
        guard.assertManaged(rel);
        Path target = guard.resolve(workspaceRootOf(harness, uid), rel);

        /*
         * 先确认目标存在。
         *
         * 框架的 delete 对「根本不存在的路径」也返回成功，于是页面会对一个早已不存在的东西
         * 弹「已删除」—— 看着无害，但那是假话：两个标签页同时开着这一页时，
         * 第二个人永远不知道自己删的是空气。这里回 404，页面据此提示刷新。
         */
        if (!Files.exists(target, LinkOption.NOFOLLOW_LINKS)) {
            throw new WorkspaceAdminException("目标不存在（可能已被删除）: " + rel, true);
        }
        if (Files.isSymbolicLink(target)) {
            throw new WorkspaceAdminException("不允许删除符号链接: " + rel);
        }
        try {
            if (Files.isDirectory(target, LinkOption.NOFOLLOW_LINKS)) {
                try (Stream<Path> children = Files.list(target)) {
                    if (children.findAny().isPresent()) {
                        throw new WorkspaceAdminException(
                                "目录非空，本页只允许删除空目录（避免误删整个目录）: " + rel);
                    }
                }
            }
            Files.delete(target);
        } catch (WorkspaceAdminException e) {
            throw e;
        } catch (IOException e) {
            throw new WorkspaceAdminException("删除失败: " + rel + "（" + e.getMessage() + "）");
        }
        log.info("[Workspace] 删除 {} / {} / {}", agentName, uid, rel);
        return new WorkspaceViews.DeleteResult(rel, true);
    }

    // ==================== 内部 ====================

    private HarnessAgent harnessOf(String agentName) {
        if (agentName == null || agentName.isBlank()) {
            throw new WorkspaceAdminException("agentName 不能为空");
        }
        Agent agent = agentManager.get(agentName);
        if (agent == null) {
            throw new WorkspaceAdminException("agent 不存在或未装配: " + agentName, true);
        }
        if (!(agent instanceof HarnessAgent harness)) {
            throw new WorkspaceAdminException("只有 HARNESS agent 有工作区: " + agentName);
        }
        return harness;
    }

    /**
     * 本地工作区实际布局：{@code <agent workspace>/<userId>/}。
     *
     * <p>本机模式的 Harness overlay 没有把用户运行目录稳定映射成统一的虚拟根，
     * 因此这里直接使用框架给出的 agent workspace 物理路径。Sandbox 模式不会走本类。
     */
    private static Path workspaceRootOf(HarnessAgent harness, String userId) {
        WorkspaceManager manager = harness.getWorkspaceManager();
        Path agentRoot = manager == null || manager.getWorkspace() == null
                ? null : manager.getWorkspace().toAbsolutePath().normalize();
        if (agentRoot == null) {
            throw new WorkspaceAdminException("该 agent 没有可用的本地工作区");
        }
        if (userId == null) {
            return agentRoot;
        }
        Path userRoot = agentRoot.resolve(userId).normalize();
        if (!userRoot.startsWith(agentRoot)) {
            throw new WorkspaceAdminException("userId 越出工作区根目录: " + userId);
        }
        return userRoot;
    }

    /** 目录路径归一化：空 / {@code /} 表示根；其余过 Guard 的纯字符串校验。 */
    private String normalizeDirPath(String rawPath) {
        if (rawPath == null || rawPath.isBlank() || "/".equals(rawPath.trim())) {
            return "";
        }
        return guard.validate(rawPath);
    }

    private static String normalizeUserId(String userId) {
        if (userId == null || userId.isBlank()) {
            // 留空 = 工作区基线（模板层 / 无命名空间层）。这是合法视图，不是错误。
            return null;
        }
        String trimmed = userId.trim();
        if (!USER_ID.matcher(trimmed).matches()) {
            throw new WorkspaceAdminException(
                    "userId 非法（只允许字母、数字、下划线、连字符，1-64 位）: " + userId);
        }
        return trimmed;
    }

    private static boolean isRegularFile(Path path) {
        return Files.isRegularFile(path, LinkOption.NOFOLLOW_LINKS);
    }
}

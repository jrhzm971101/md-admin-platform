package com.md.agentplatform.server.workspace;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.md.agentplatform.model.workspace.response.WorkspaceCodeReviewViews;
import com.md.agentplatform.model.workspace.response.WorkspaceCodeReviewViews.ChangesView;
import com.md.agentplatform.server.agent.AgentDefinitionResolver;
import com.md.agentplatform.server.agent.AgentManager;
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
import org.apache.commons.compress.archivers.tar.TarArchiveEntry;
import org.apache.commons.compress.archivers.tar.TarArchiveInputStream;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.stereotype.Service;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Base64;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.regex.Pattern;

/**
 * Harness 代码改动的基线记录与 git diff 计算。
 *
 * <p>工作区里的 git 仓库位于 {@code /workspace/code/...}。在根 Harness Agent 每次行动前，
 * 中间件调用 {@link #ensureBaseline} 把每个仓库的 HEAD 写进
 * {@code /workspace/.md-platform/code-review/baselines/<runId>.json}；之后无论 Agent 是提交、
 * 未提交还是新增未跟踪文件，都能以这个 baseSha 对照出本轮改动。
 *
 * <p>所有 git 命令都在沙箱内执行，且仅操作基线中登记过、路径以 {@code code/} 开头的仓库。
 */
@Service
public class CodeReviewService {

    private static final Logger log = LoggerFactory.getLogger(CodeReviewService.class);

    private static final Pattern USER_ID = Pattern.compile("[A-Za-z0-9_\\-]{1,64}");
    private static final Pattern SESSION_ID = Pattern.compile("[A-Za-z0-9_.:@\\-]{1,255}");
    private static final Pattern RUN_ID = Pattern.compile("[A-Za-z0-9_.+:@\\-]{1,160}");
    private static final int MAX_REPOS = 12;
    private static final int MAX_UNTRACKED_FILES = 200;
    private static final int MAX_COMMITS = 100;

    private final ObjectProvider<AgentManager> agentManagerProvider;
    private final AgentDefinitionResolver definitionResolver;
    private final SessionReusableKubernetesSandboxClient sandboxClient;
    private final SandboxProperties sandboxProperties;
    private final PlatformRuntimeProperties runtimeProperties;
    private final ObjectProvider<SandboxSnapshotSpec> snapshotSpecProvider;
    private final ObjectMapper objectMapper;

    /** 已有非空仓库基线的 run，避免每个工具批次都重复进沙箱扫描。 */
    private final Set<String> baselineComplete = ConcurrentHashMap.newKeySet();

    public CodeReviewService(
            ObjectProvider<AgentManager> agentManagerProvider,
            AgentDefinitionResolver definitionResolver,
            SessionReusableKubernetesSandboxClient sandboxClient,
            SandboxProperties sandboxProperties,
            PlatformRuntimeProperties runtimeProperties,
            @Qualifier("agentSandboxSnapshotSpec")
            ObjectProvider<SandboxSnapshotSpec> snapshotSpecProvider,
            ObjectMapper objectMapper) {
        this.agentManagerProvider = agentManagerProvider;
        this.definitionResolver = definitionResolver;
        this.sandboxClient = sandboxClient;
        this.sandboxProperties = sandboxProperties;
        this.runtimeProperties = runtimeProperties;
        this.snapshotSpecProvider = snapshotSpecProvider;
        this.objectMapper = objectMapper;
    }

    // ==================================================================================
    // 基线
    // ==================================================================================

    /**
     * 在根 Harness Agent 行动前捕获仓库基线。允许重复调用：一旦该 run 已记录到至少一个仓库，
     * 后续调用直接返回；首次行动时仓库还没 clone 出来则写入空基线，下一个行动继续补抓。
     */
    public synchronized void ensureBaseline(String agentName, String userId, String sessionId, String runId) {
        if (!sandboxProperties.isEnabled()) {
            return;
        }
        String uid = normalizeUserId(userId);
        String sid = normalizeSessionId(sessionId);
        String rid = normalizeRunId(runId);
        String cacheKey = agentName + "|" + sid + "|" + rid;
        if (baselineComplete.contains(cacheKey)) {
            return;
        }
        HarnessAgent harness = harnessOf(agentName);
        IsolationScope scope = isolationScope(agentName);
        RuntimeContext context = RuntimeContext.builder().userId(uid).sessionId(sid).build();
        try (LiveSandbox live = resumeLive(harness, scope, uid, sid)) {
            Sandbox sandbox = live.sandbox();
            String root = workspaceRoot();
            String baselinePath = baselinePath(root, rid);
            ObjectNode baseline = readJsonFile(sandbox, context, baselinePath);
            if (baseline != null && baseline.path("repos").isArray()
                    && !baseline.path("repos").isEmpty()) {
                baselineComplete.add(cacheKey);
                return;
            }
            if (baseline == null) {
                baseline = objectMapper.createObjectNode();
                baseline.put("runId", rid);
                baseline.put("agentName", agentName);
                baseline.put("userId", uid);
                baseline.put("sessionId", sid);
                baseline.put("capturedAtMs", System.currentTimeMillis());
                baseline.putArray("repos");
            }
            ArrayNode repos = (ArrayNode) baseline.path("repos");
            Set<String> known = new LinkedHashSet<>();
            repos.forEach(item -> known.add(item.path("path").asText("")));
            for (RepoHead head : scanRepos(sandbox, context, root)) {
                if (known.contains(head.path()) || repos.size() >= MAX_REPOS) {
                    continue;
                }
                ObjectNode item = repos.addObject();
                item.put("path", head.path());
                item.put("branch", head.branch());
                item.put("sha", head.sha());
                known.add(head.path());
            }
            baseline.put("updatedAtMs", System.currentTimeMillis());
            writeTextFile(sandbox, context, baselinePath, baseline.toString());
            if (!repos.isEmpty()) {
                baselineComplete.add(cacheKey);
            }
        } catch (Exception error) {
            log.debug("[CodeReview] 捕获基线失败 {} / {}: {}", agentName, sid, error.getMessage());
            throw error instanceof WorkspaceAdminException admin
                    ? admin : new WorkspaceAdminException("捕获代码改动基线失败: " + error.getMessage());
        }
    }

    private List<RepoHead> scanRepos(Sandbox sandbox, RuntimeContext context, String root) {
        String codeDir = root + "/code";
        String find = "find " + q(codeDir) + " -maxdepth 6 -type d -name .git -prune -print 2>/dev/null";
        ExecResult result = exec(sandbox, context, find, 30);
        if (result == null || !result.ok()) {
            return List.of();
        }
        List<RepoHead> heads = new ArrayList<>();
        for (String line : lines(result.stdout())) {
            String gitDir = line.trim();
            if (!gitDir.startsWith(codeDir + "/") || !gitDir.endsWith("/.git")) {
                continue;
            }
            String absRepo = gitDir.substring(0, gitDir.length() - "/.git".length());
            String rel = relativeToRoot(root, absRepo);
            if (rel == null || !safeRepoSegments(rel)) {
                continue;
            }
            String sha = git(sandbox, context, absRepo, "rev-parse HEAD");
            if (sha.isBlank()) {
                continue;
            }
            String branch = git(sandbox, context, absRepo, "rev-parse --abbrev-ref HEAD");
            heads.add(new RepoHead(rel, branch.isBlank() ? "HEAD" : branch, sha));
            if (heads.size() >= MAX_REPOS) {
                break;
            }
        }
        return heads;
    }

    // ==================================================================================
    // 改动摘要
    // ==================================================================================

    public ChangesView changes(String agentName, String userId, String sessionId, String requestedRunId) {
        String uid = normalizeUserId(userId);
        String sid = normalizeSessionId(sessionId);
        if (!sandboxProperties.isEnabled()) {
            return emptyChanges(agentName, uid, sid, blankToNull(requestedRunId),
                    "当前未启用沙箱，代码改动审查仅支持 Harness 沙箱工作区");
        }
        HarnessAgent harness = harnessOf(agentName);
        IsolationScope scope = isolationScope(agentName);
        RuntimeContext context = RuntimeContext.builder().userId(uid).sessionId(sid).build();
        String root = workspaceRoot();
        try (LiveSandbox live = resumeLive(harness, scope, uid, sid)) {
            Sandbox sandbox = live.sandbox();
            BaselineRef baselineRef = resolveBaseline(sandbox, context, root, requestedRunId);
            if (baselineRef == null) {
                return emptyChanges(agentName, uid, sid, blankToNull(requestedRunId),
                        "本轮尚未记录到代码基线；Harness Agent 修改 /workspace/code 下的仓库后会自动生成");
            }
            ObjectNode baseline = baselineRef.json();
            String runId = baseline.path("runId").asText(baselineRef.runId());
            List<WorkspaceCodeReviewViews.RepoChanges> repos = new ArrayList<>();
            boolean truncated = false;
            for (JsonNode repoNode : baseline.path("repos")) {
                String rel = repoNode.path("path").asText("");
                String baseSha = repoNode.path("sha").asText("");
                if (!safeRepoSegments(rel) || baseSha.isBlank()) {
                    continue;
                }
                RepoDiff diff = repoChanges(sandbox, context, root, rel, baseSha);
                if (diff == null) {
                    continue;
                }
                truncated |= diff.truncated();
                repos.add(diff.toView());
            }
            ChangesView view = new ChangesView(
                    agentName, uid, sid, runId, "LIVE_SANDBOX", truncated,
                    repos.isEmpty() ? "当前 run 没有记录到可比较的代码仓库" : null, List.copyOf(repos));
            cacheReport(sandbox, context, root, view);
            return view;
        } catch (Exception liveError) {
            log.debug("[CodeReview] {} / {} 实时沙箱不可用，尝试读取 TOS 缓存: {}",
                    agentName, sid, liveError.getMessage());
            ChangesView cached = readCachedReport(harness, scope, uid, sid, requestedRunId);
            if (cached != null) {
                return cached;
            }
            return emptyChanges(agentName, uid, sid, blankToNull(requestedRunId),
                    "实时沙箱不可用，且 TOS 快照中没有保存本轮改动报告");
        }
    }

    /** 列出会话里已记录基线的 run（按基线时间倒序），供工作区改动记录页选择。 */
    public List<WorkspaceCodeReviewViews.RunBaseline> listRuns(String agentName, String userId, String sessionId) {
        String uid = normalizeUserId(userId);
        String sid = normalizeSessionId(sessionId);
        List<WorkspaceCodeReviewViews.RunBaseline> runs = new ArrayList<>();
        if (!sandboxProperties.isEnabled()) {
            return runs;
        }
        HarnessAgent harness = harnessOf(agentName);
        IsolationScope scope = isolationScope(agentName);
        RuntimeContext context = RuntimeContext.builder().userId(uid).sessionId(sid).build();
        String root = workspaceRoot();
        try (LiveSandbox live = resumeLive(harness, scope, uid, sid)) {
            Sandbox sandbox = live.sandbox();
            ExecResult listing = exec(sandbox, context,
                    "ls -1 " + q(reviewDir(root) + "/baselines") + " 2>/dev/null", 15);
            if (listing == null || !listing.ok()) {
                return runs;
            }
            for (String name : lines(listing.stdout())) {
                if (!name.endsWith(".json")) {
                    continue;
                }
                String runId = name.substring(0, name.length() - ".json".length());
                if (!RUN_ID.matcher(runId).matches()) {
                    continue;
                }
                ObjectNode json = readJsonFile(sandbox, context, baselinePath(root, runId));
                if (json == null) {
                    continue;
                }
                runs.add(new WorkspaceCodeReviewViews.RunBaseline(
                        runId, json.path("capturedAtMs").asLong(0L), json.path("repos").size()));
            }
            runs.sort(Comparator.comparingLong(WorkspaceCodeReviewViews.RunBaseline::capturedAtMs).reversed());
        } catch (Exception error) {
            log.debug("[CodeReview] 列出基线失败 {} / {}: {}", agentName, sid, error.getMessage());
        }
        return runs;
    }

    // ==================================================================================
    // 单文件对照
    // ==================================================================================

    public WorkspaceCodeReviewViews.FileDiffView fileDiff(
            String agentName, String userId, String sessionId, String requestedRunId,
            String repoRel, String rawPath) {
        String uid = normalizeUserId(userId);
        String sid = normalizeSessionId(sessionId);
        String rel = normalizeRepoPath(repoRel);
        String path = normalizeRepoFilePath(rawPath);
        HarnessAgent harness = harnessOf(agentName);
        IsolationScope scope = isolationScope(agentName);
        RuntimeContext context = RuntimeContext.builder().userId(uid).sessionId(sid).build();
        String root = workspaceRoot();
        try (LiveSandbox live = resumeLive(harness, scope, uid, sid)) {
            Sandbox sandbox = live.sandbox();
            BaselineRef baselineRef = resolveBaseline(sandbox, context, root, requestedRunId);
            if (baselineRef == null) {
                return missingFileView(agentName, uid, sid, blankToNull(requestedRunId), "LIVE_SANDBOX",
                        rel, path, "本轮尚未记录到代码基线");
            }
            ObjectNode baseline = baselineRef.json();
            String runId = baseline.path("runId").asText(baselineRef.runId());
            String baseSha = "";
            for (JsonNode repo : baseline.path("repos")) {
                if (rel.equals(repo.path("path").asText(""))) {
                    baseSha = repo.path("sha").asText("");
                    break;
                }
            }
            if (baseSha.isBlank()) {
                return missingFileView(agentName, uid, sid, runId, "LIVE_SANDBOX", rel, path,
                        "该仓库不在本轮基线中");
            }
            String absRepo = root + "/" + rel;
            if (!isRepoPresent(sandbox, context, absRepo)) {
                return missingFileView(agentName, uid, sid, runId, "LIVE_SANDBOX", rel, path,
                        "仓库目录已不存在");
            }
            String oldPath = renamedOldPath(sandbox, context, absRepo, baseSha, path);
            String effectiveOldPath = oldPath == null ? path : oldPath;
            int limit = Math.max(32 * 1024,
                    Math.min(runtimeProperties.getWorkspace().getRuntimeReadBytes(), 1024 * 1024));
            Blob oldBlob = gitShowBlob(sandbox, context, absRepo, baseSha, effectiveOldPath, limit);
            Blob newBlob = readWorkdirBlob(sandbox, context, absRepo + "/" + path, limit);
            String status;
            if (oldBlob == null && newBlob == null) {
                return missingFileView(agentName, uid, sid, runId, "LIVE_SANDBOX", rel, path,
                        "基线和工作区都没有这个文件");
            } else if (oldBlob == null) {
                status = "added";
            } else if (newBlob == null) {
                status = "deleted";
            } else {
                status = oldPath != null ? "renamed" : "modified";
            }
            boolean binary = (oldBlob != null && oldBlob.binary())
                    || (newBlob != null && newBlob.binary());
            boolean truncated = (oldBlob != null && oldBlob.truncated())
                    || (newBlob != null && newBlob.truncated());
            String oldContent = oldBlob == null || binary ? "" : oldBlob.text();
            String newContent = newBlob == null || binary ? "" : newBlob.text();
            String patch = binary ? "" : loadPatch(sandbox, context, absRepo, baseSha, path,
                    oldBlob == null, oldPath);
            long[] counts = patchCounts(patch);
            return new WorkspaceCodeReviewViews.FileDiffView(
                    agentName, uid, sid, runId, "LIVE_SANDBOX", rel, path,
                    oldPath, status, oldContent, newContent, patch,
                    counts[0], counts[1], binary, truncated, null);
        } catch (Exception liveError) {
            log.debug("[CodeReview] 读取实时文件对照失败 {} / {} {}: {}",
                    agentName, sid, rel, liveError.getMessage());
            return missingFileView(agentName, uid, sid, blankToNull(requestedRunId), "TOS_CACHE",
                    rel, path, "实时沙箱不可用；文件级对照需要存活沙箱，TOS 仅保存改动摘要");
        }
    }

    // ==================================================================================
    // git 计算
    // ==================================================================================

    private RepoDiff repoChanges(Sandbox sandbox, RuntimeContext context, String root,
                                 String rel, String baseSha) {
        String absRepo = root + "/" + rel;
        if (!isRepoPresent(sandbox, context, absRepo)) {
            return null;
        }
        String headSha = git(sandbox, context, absRepo, "rev-parse HEAD");
        String branch = git(sandbox, context, absRepo, "rev-parse --abbrev-ref HEAD");
        int ahead = parseInt(git(sandbox, context, absRepo, "rev-list --count " + q(baseSha) + "..HEAD"));
        boolean dirty = !gitRaw(sandbox, context, absRepo, "status --porcelain", 2).isBlank();
        boolean remoteContains = !gitRaw(sandbox, context, absRepo,
                "branch -r --contains HEAD", 2).isBlank();
        boolean pushed = remoteContains && !dirty;

        Map<String, WorkspaceCodeReviewViews.FileChange> files = new LinkedHashMap<>();
        Map<String, long[]> numstat = parseNumstat(sandbox, context, absRepo, baseSha);
        // name-status：A/M/D/Rxxx/Cxxx/T。使用 -z 获取未转义的原始 UTF-8 路径，
        // 避免 git 默认把中文文件名输出成带引号的八进制转义串。
        ExecResult nameStatus = gitRawRaw(sandbox, context, absRepo,
                "diff --name-status -z -M " + q(baseSha), 30);
        if (nameStatus != null && nameStatus.ok()) {
            for (NameStatusEntry entry : parseNameStatusZ(nameStatus.stdout())) {
                String code = entry.code();
                String status = statusOf(code);
                String oldPath = entry.oldPath();
                String path = entry.path();
                long[] stat = numstat.getOrDefault(path, new long[]{0, 0});
                boolean binary = stat[0] < 0;
                files.put(path, new WorkspaceCodeReviewViews.FileChange(
                        path, oldPath, status,
                        binary ? 0 : Math.max(0, stat[0]),
                        binary ? 0 : Math.max(0, stat[1]), binary));
            }
        }
        boolean truncated = false;
        ExecResult untracked = gitRawRaw(sandbox, context, absRepo,
                "ls-files --others --exclude-standard -z", 30);
        if (untracked != null && untracked.ok() && !untracked.stdout().isEmpty()) {
            String[] paths = untracked.stdout().split("\0");
            int added = 0;
            for (String path : paths) {
                if (path.isBlank() || files.containsKey(path)) {
                    continue;
                }
                if (added >= MAX_UNTRACKED_FILES) {
                    truncated = true;
                    break;
                }
                added++;
                Blob blob = readWorkdirBlob(sandbox, context, absRepo + "/" + path, 512 * 1024);
                if (blob == null) {
                    continue;
                }
                long additions = blob.binary() ? 0 : countLines(blob.text());
                files.put(path, new WorkspaceCodeReviewViews.FileChange(
                        path, null, "added", additions, 0, blob.binary()));
            }
        }
        List<WorkspaceCodeReviewViews.FileChange> sortedFiles = files.values().stream()
                .sorted(Comparator.comparing(WorkspaceCodeReviewViews.FileChange::path))
                .toList();
        List<WorkspaceCodeReviewViews.CommitInfo> commits = new ArrayList<>();
        ExecResult log = gitRawRaw(sandbox, context, absRepo,
                "log --format=%H%x1f%s%x1f%aI " + q(baseSha + "..HEAD"), 30);
        if (log != null && log.ok()) {
            for (String line : lines(log.stdout())) {
                String[] cols = line.split("\u001f", -1);
                if (cols.length < 3) {
                    continue;
                }
                commits.add(new WorkspaceCodeReviewViews.CommitInfo(
                        cols[0], cols[0].length() > 8 ? cols[0].substring(0, 8) : cols[0],
                        cols[1], cols[2]));
                if (commits.size() >= MAX_COMMITS) {
                    break;
                }
            }
        }
        return new RepoDiff(rel, repoNames(rel), branch.isBlank() ? "HEAD" : branch,
                baseSha, headSha.isBlank() ? baseSha : headSha, ahead, pushed, dirty,
                sortedFiles, commits, truncated);
    }

    private Map<String, long[]> parseNumstat(Sandbox sandbox, RuntimeContext context,
                                             String absRepo, String baseSha) {
        Map<String, long[]> result = new LinkedHashMap<>();
        ExecResult numstat = gitRawRaw(sandbox, context, absRepo,
                "diff --numstat -z -M " + q(baseSha), 30);
        if (numstat == null || !numstat.ok() || numstat.stdout().isEmpty()) {
            return result;
        }
        String[] tokens = numstat.stdout().split("\0", -1);
        for (int i = 0; i < tokens.length; i++) {
            String token = tokens[i];
            if (token.isBlank()) {
                continue;
            }
            String[] cols = token.split("\t", -1);
            if (cols.length < 3) {
                continue;
            }
            long add = parseStat(cols[0]);
            long del = parseStat(cols[1]);
            String path = cols[2];
            if (path.isEmpty() && i + 2 < tokens.length) {
                // rename：空路径后跟 oldPath、newPath 两个 NUL 分隔 token
                path = tokens[i + 2];
                i += 2;
            }
            if (!path.isBlank()) {
                result.put(path, new long[]{add, del});
            }
        }
        return result;
    }

    /**
     * 解析 {@code git diff --name-status -z}。
     *
     * <p>每条记录是 {@code 状态\0路径\0}；重命名/复制是
     * {@code Rxxx\0旧路径\0新路径\0}。路径全程不做 Git 引号解码，
     * 直接保留仓库里的原始 UTF-8 文件名。
     */
    static List<NameStatusEntry> parseNameStatusZ(String stdout) {
        List<NameStatusEntry> entries = new ArrayList<>();
        if (stdout == null || stdout.isEmpty()) {
            return entries;
        }
        String[] tokens = stdout.split("\0", -1);
        int index = 0;
        while (index < tokens.length) {
            String codeToken = tokens[index++].trim();
            if (codeToken.isEmpty()) {
                continue;
            }
            String code = codeToken.substring(0, 1);
            if (("R".equals(code) || "C".equals(code)) && index + 1 < tokens.length) {
                String oldPath = tokens[index++];
                String newPath = tokens[index++];
                if (!newPath.isEmpty()) {
                    entries.add(new NameStatusEntry(code, oldPath, newPath));
                }
            } else if (index < tokens.length) {
                String path = tokens[index++];
                if (!path.isEmpty()) {
                    entries.add(new NameStatusEntry(code, null, path));
                }
            }
        }
        return entries;
    }

    private String renamedOldPath(Sandbox sandbox, RuntimeContext context, String absRepo,
                                  String baseSha, String newPath) {
        ExecResult result = gitRawRaw(sandbox, context, absRepo,
                "diff --name-status -z -M " + q(baseSha) + " -- " + q(newPath), 15);
        if (result == null || !result.ok()) {
            return null;
        }
        for (NameStatusEntry entry : parseNameStatusZ(result.stdout())) {
            if ("R".equals(entry.code())) {
                return entry.oldPath();
            }
        }
        return null;
    }

    private String loadPatch(Sandbox sandbox, RuntimeContext context, String absRepo, String baseSha,
                             String path, boolean added, String oldPath) {
        ExecResult result;
        if (added) {
            String full = absRepo + "/" + path;
            result = exec(sandbox, context,
                    "git -C " + q(absRepo) + " diff --no-index -- /dev/null " + q(full)
                            + " 2>/dev/null || true", 20);
        } else {
            result = gitRawRaw(sandbox, context, absRepo,
                    "diff " + q(baseSha) + " -- " + q(path), 20);
        }
        if (result == null || result.stdout() == null) {
            return "";
        }
        String patch = result.stdout();
        return patch.length() > 400_000 ? patch.substring(0, 400_000) + "\n... (patch truncated)" : patch;
    }

    private Blob gitShowBlob(Sandbox sandbox, RuntimeContext context, String absRepo,
                             String baseSha, String path, int limit) {
        String spec = baseSha + ":" + path;
        ExecResult exists = exec(sandbox, context,
                "git -C " + q(absRepo) + " cat-file -e " + q(spec) + " 2>/dev/null", 15);
        if (exists == null || !exists.ok()) {
            return null;
        }
        // base64 一字节一行时 MIME 解码可直接还原任意二进制；先取 limit+1 判断截断
        ExecResult read = exec(sandbox, context,
                "git -C " + q(absRepo) + " show " + q(spec) + " | head -c " + (limit + 1)
                        + " | base64", 30);
        if (read == null || !read.ok()) {
            throw new WorkspaceAdminException("读取基线文件失败: " + path);
        }
        return decodeBlob(read.stdout(), limit);
    }

    private Blob readWorkdirBlob(Sandbox sandbox, RuntimeContext context, String absPath, int limit) {
        ExecResult exists = exec(sandbox, context,
                "test -f " + q(absPath) + " && echo yes || true", 15);
        if (exists == null || !exists.ok() || !exists.stdout().contains("yes")) {
            return null;
        }
        ExecResult read = exec(sandbox, context,
                "head -c " + (limit + 1) + " -- " + q(absPath) + " | base64", 30);
        if (read == null || !read.ok()) {
            throw new WorkspaceAdminException("读取工作区文件失败: " + absPath);
        }
        return decodeBlob(read.stdout(), limit);
    }

    private static Blob decodeBlob(String base64, int limit) {
        byte[] decoded;
        try {
            decoded = Base64.getMimeDecoder().decode(base64 == null ? "" : base64);
        } catch (IllegalArgumentException error) {
            return new Blob("", true, false);
        }
        boolean truncated = decoded.length > limit;
        int length = Math.min(decoded.length, limit);
        boolean binary = false;
        for (int i = 0; i < length; i++) {
            if (decoded[i] == 0) {
                binary = true;
                break;
            }
        }
        String text = binary ? "" : new String(decoded, 0, length, StandardCharsets.UTF_8);
        return new Blob(text, binary, truncated);
    }

    // ==================================================================================
    // TOS 缓存回退
    // ==================================================================================

    private void cacheReport(Sandbox sandbox, RuntimeContext context, String root, ChangesView view) {
        try {
            String path = reviewDir(root) + "/reports/" + normalizeRunId(view.runId()) + ".json";
            writeTextFile(sandbox, context, path, objectMapper.writeValueAsString(view));
        } catch (Exception error) {
            log.debug("[CodeReview] 写改动报告缓存失败: {}", error.getMessage());
        }
    }

    private ChangesView readCachedReport(HarnessAgent harness, IsolationScope scope,
                                         String uid, String sid, String requestedRunId) {
        try {
            String stateJson = loadSandboxStateJson(harness, scope, uid, sid);
            SandboxSnapshotSpec spec = snapshotSpecProvider.getIfAvailable();
            if (!(spec instanceof RemoteSnapshotSpec remote)) {
                return null;
            }
            String snapshotId = WorkspaceRuntimeService.snapshotIdFromState(objectMapper, stateJson);
            RemoteSnapshotClient client = remote.getClient();
            if (snapshotId.isBlank() || !client.exists(snapshotId)) {
                return null;
            }
            String root = workspaceRoot();
            String wantedPrefix = ".md-platform/code-review/reports/";
            try (InputStream input = client.download(snapshotId);
                 TarArchiveInputStream tar = new TarArchiveInputStream(input)) {
                Map<String, byte[]> reports = new LinkedHashMap<>();
                TarArchiveEntry entry;
                while ((entry = tar.getNextTarEntry()) != null) {
                    if (!entry.isFile()) {
                        continue;
                    }
                    String name = normalizeArchiveName(entry.getName());
                    if (name == null || !name.startsWith(wantedPrefix) || !name.endsWith(".json")) {
                        continue;
                    }
                    byte[] bytes = tar.readNBytes(2 * 1024 * 1024);
                    reports.put(name.substring(wantedPrefix.length()), bytes);
                }
                if (reports.isEmpty()) {
                    return null;
                }
                Map.Entry<String, byte[]> chosen = reports.entrySet().stream()
                        .filter(item -> requestedRunId == null || requestedRunId.isBlank()
                                || item.getKey().equals(normalizeRunId(requestedRunId) + ".json"))
                        .max(Comparator.comparing(Map.Entry::getKey))
                        .orElse(null);
                if (chosen == null) {
                    return null;
                }
                ChangesView parsed = objectMapper.readValue(
                        chosen.getValue(), ChangesView.class);
                return new ChangesView(parsed.agentName(), parsed.userId(), parsed.sessionId(),
                        parsed.runId(), "TOS_CACHE", parsed.truncated(), parsed.message(), parsed.repos());
            }
        } catch (Exception error) {
            log.debug("[CodeReview] 读取 TOS 改动缓存失败: {}", error.getMessage());
            return null;
        }
    }

    // ==================================================================================
    // 沙箱文件与命令辅助
    // ==================================================================================

    private ObjectNode readJsonFile(Sandbox sandbox, RuntimeContext context, String absPath) {
        Blob blob = readWorkdirBlob(sandbox, context, absPath, 2 * 1024 * 1024);
        if (blob == null || blob.binary() || blob.text().isBlank()) {
            return null;
        }
        try {
            JsonNode node = objectMapper.readTree(blob.text());
            return node instanceof ObjectNode object ? object : null;
        } catch (Exception error) {
            return null;
        }
    }

    private void writeTextFile(Sandbox sandbox, RuntimeContext context, String absPath, String content) {
        String dir = absPath.substring(0, absPath.lastIndexOf('/'));
        String encoded = Base64.getEncoder().encodeToString(
                (content == null ? "" : content).getBytes(StandardCharsets.UTF_8));
        String command = "mkdir -p " + q(dir) + " && printf '%s' " + q(encoded)
                + " | base64 -d > " + q(absPath);
        ExecResult result = exec(sandbox, context, command, 20);
        if (result == null || !result.ok()) {
            throw new WorkspaceAdminException("写入沙箱文件失败: " + absPath);
        }
    }

    private boolean isRepoPresent(Sandbox sandbox, RuntimeContext context, String absRepo) {
        ExecResult result = exec(sandbox, context,
                "test -d " + q(absRepo + "/.git") + " && echo yes || true", 15);
        return result != null && result.ok() && result.stdout().contains("yes");
    }

    private String git(Sandbox sandbox, RuntimeContext context, String absRepo, String args) {
        ExecResult result = gitRawRaw(sandbox, context, absRepo, args, 15);
        return result == null || !result.ok() ? "" : result.stdout().trim();
    }

    private String gitRaw(Sandbox sandbox, RuntimeContext context, String absRepo, String args, int timeout) {
        ExecResult result = gitRawRaw(sandbox, context, absRepo, args, timeout);
        return result == null || !result.ok() ? "" : result.stdout();
    }

    private ExecResult gitRawRaw(Sandbox sandbox, RuntimeContext context, String absRepo,
                                 String args, int timeout) {
        return exec(sandbox, context, "git -C " + q(absRepo) + " " + args + " 2>/dev/null", timeout);
    }

    private ExecResult exec(Sandbox sandbox, RuntimeContext context, String command, int timeout) {
        try {
            return sandbox.exec(context, command, timeout);
        } catch (Exception error) {
            throw new WorkspaceAdminException("执行沙箱命令失败: " + error.getMessage());
        }
    }

    private BaselineRef resolveBaseline(Sandbox sandbox, RuntimeContext context, String root,
                                        String requestedRunId) {
        if (requestedRunId != null && !requestedRunId.isBlank()) {
            String runId = normalizeRunId(requestedRunId);
            ObjectNode json = readJsonFile(sandbox, context, baselinePath(root, runId));
            return json == null ? null : new BaselineRef(runId, json);
        }
        ExecResult listing = exec(sandbox, context,
                "ls -1t " + q(reviewDir(root) + "/baselines") + "/*.json 2>/dev/null | head -n 1", 15);
        if (listing == null || !listing.ok()) {
            return null;
        }
        String path = lines(listing.stdout()).stream().findFirst().orElse("");
        if (!path.endsWith(".json")) {
            return null;
        }
        String name = path.substring(path.lastIndexOf('/') + 1);
        String runId = name.substring(0, name.length() - ".json".length());
        if (!RUN_ID.matcher(runId).matches()) {
            return null;
        }
        ObjectNode json = readJsonFile(sandbox, context, path);
        return json == null ? null : new BaselineRef(runId, json);
    }

    private String loadSandboxStateJson(HarnessAgent harness, IsolationScope isolationScope,
                                        String userId, String sessionId) {
        if (harness.getStateStore() == null) {
            throw new WorkspaceAdminException("该 Agent 没有状态存储，无法定位代码审查沙箱", true);
        }
        RuntimeContext context = RuntimeContext.builder().userId(userId).sessionId(sessionId).build();
        SandboxIsolationKey key = SandboxIsolationKey.resolve(
                        isolationScope, context, harness.getAgentId())
                .orElseThrow(() -> new WorkspaceAdminException(
                        "当前 Sandbox 隔离范围无法定位到会话", true));
        SessionSandboxStateStore stateStore =
                new SessionSandboxStateStore(harness.getStateStore(), harness.getAgentId());
        try {
            return stateStore.load(key).orElseThrow(() -> new WorkspaceAdminException(
                    "该会话还没有运行态沙箱", true));
        } catch (WorkspaceAdminException e) {
            throw e;
        } catch (Exception e) {
            throw new WorkspaceAdminException("读取 Sandbox 状态失败: " + e.getMessage());
        }
    }

    private LiveSandbox resumeLive(HarnessAgent harness, IsolationScope isolationScope,
                                   String userId, String sessionId) {
        String stateJson = loadSandboxStateJson(harness, isolationScope, userId, sessionId);
        SandboxState state = sandboxClient.deserializeState(
                stateJson, snapshotSpecProvider.getIfAvailable());
        return new LiveSandbox(sandboxClient.resume(state));
    }

    private HarnessAgent harnessOf(String agentName) {
        if (agentName == null || agentName.isBlank()) {
            throw new WorkspaceAdminException("agentName 不能为空");
        }
        Agent agent = agentManagerProvider.getObject().get(agentName);
        if (agent == null) {
            throw new WorkspaceAdminException("agent 不存在或未装配: " + agentName, true);
        }
        if (!(agent instanceof HarnessAgent harness)) {
            throw new WorkspaceAdminException("只有 HARNESS agent 有代码改动审查: " + agentName);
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
            return IsolationScope.valueOf(configured.trim().toUpperCase(Locale.ROOT));
        } catch (IllegalArgumentException error) {
            throw new WorkspaceAdminException(
                    "Agent " + agentName + " 的 isolation-scope 非法: " + configured);
        }
    }

    private String workspaceRoot() {
        String root = sandboxProperties.getWorkspaceRoot();
        if (root == null || root.isBlank()) {
            root = "/workspace";
        }
        root = root.trim();
        while (root.length() > 1 && root.endsWith("/")) {
            root = root.substring(0, root.length() - 1);
        }
        return root;
    }

    private static String reviewDir(String root) {
        return root + "/.md-platform/code-review";
    }

    private static String baselinePath(String root, String runId) {
        return reviewDir(root) + "/baselines/" + runId + ".json";
    }

    private static String relativeToRoot(String root, String abs) {
        String prefix = root + "/";
        if (!abs.startsWith(prefix)) {
            return null;
        }
        return abs.substring(prefix.length());
    }

    private static boolean safeRepoSegments(String rel) {
        if (rel == null || !rel.startsWith("code/")) {
            return false;
        }
        String[] parts = rel.split("/");
        if (parts.length < 2 || parts.length > 10) {
            return false;
        }
        for (String part : parts) {
            if (part.isEmpty() || ".".equals(part) || "..".equals(part)
                    || part.startsWith(".") || part.contains("\\")
                    || part.indexOf('\0') >= 0 || part.length() > 160) {
                return false;
            }
        }
        return true;
    }

    private static String normalizeRepoPath(String raw) {
        String rel = raw == null ? "" : raw.trim().replace('\\', '/');
        while (rel.startsWith("/")) {
            rel = rel.substring(1);
        }
        if (!safeRepoSegments(rel)) {
            throw new WorkspacePathException("代码仓库路径非法: " + raw);
        }
        return rel;
    }

    private static String normalizeRepoFilePath(String raw) {
        String path = raw == null ? "" : raw.trim().replace('\\', '/');
        if (path.isEmpty() || path.startsWith("/") || path.length() > 600
                || path.contains("\0") || path.indexOf(':') >= 0) {
            throw new WorkspacePathException("文件路径非法: " + raw);
        }
        for (String part : path.split("/")) {
            if (part.isEmpty() || ".".equals(part) || "..".equals(part)) {
                throw new WorkspacePathException("文件路径非法: " + raw);
            }
        }
        return path;
    }

    private static String normalizeUserId(String value) {
        String uid = value == null ? "" : value.trim();
        if (!USER_ID.matcher(uid).matches()) {
            throw new WorkspaceAdminException("userId 非法");
        }
        return uid;
    }

    private static String normalizeSessionId(String value) {
        String sid = value == null ? "" : value.trim();
        if (!SESSION_ID.matcher(sid).matches() || sid.contains("..")) {
            throw new WorkspaceAdminException("sessionId 非法");
        }
        return sid;
    }

    private static String normalizeRunId(String value) {
        String rid = value == null ? "" : value.trim();
        if (rid.isEmpty() || !RUN_ID.matcher(rid).matches() || rid.contains("..") || rid.contains("/")) {
            throw new WorkspaceAdminException("runId 非法");
        }
        return rid;
    }

    private static String blankToNull(String value) {
        return value == null || value.isBlank() ? null : value.trim();
    }

    private static String repoNames(String rel) {
        int slash = rel.lastIndexOf('/');
        return slash >= 0 ? rel.substring(slash + 1) : rel;
    }

    record NameStatusEntry(String code, String oldPath, String path) {
    }

    private static String statusOf(String code) {
        return switch (code) {
            case "A" -> "added";
            case "D" -> "deleted";
            case "R" -> "renamed";
            case "C" -> "copied";
            case "T" -> "type_changed";
            default -> "modified";
        };
    }

    private static long parseStat(String value) {
        try {
            return Long.parseLong(value.trim());
        } catch (NumberFormatException error) {
            return -1;
        }
    }

    private static int parseInt(String value) {
        try {
            return Integer.parseInt(value.trim());
        } catch (NumberFormatException error) {
            return 0;
        }
    }

    private static long countLines(String text) {
        if (text == null || text.isEmpty()) {
            return 0;
        }
        long count = text.chars().filter(ch -> ch == '\n').count();
        if (!text.endsWith("\n")) {
            count++;
        }
        return count;
    }

    private static long[] patchCounts(String patch) {
        long additions = 0;
        long deletions = 0;
        if (patch == null || patch.isBlank()) {
            return new long[]{0, 0};
        }
        for (String line : patch.split("\n", -1)) {
            if (line.startsWith("+++") || line.startsWith("---")) {
                continue;
            }
            if (line.startsWith("+")) {
                additions++;
            } else if (line.startsWith("-")) {
                deletions++;
            }
        }
        return new long[]{additions, deletions};
    }

    private static String normalizeArchiveName(String raw) {
        if (raw == null) {
            return null;
        }
        String name = raw.replace('\\', '/');
        while (name.startsWith("./")) {
            name = name.substring(2);
        }
        while (name.startsWith("/")) {
            name = name.substring(1);
        }
        if (name.isEmpty() || name.contains("..")) {
            return null;
        }
        return name;
    }

    private static List<String> lines(String value) {
        if (value == null || value.isBlank()) {
            return List.of();
        }
        return value.lines().map(String::trim).filter(line -> !line.isBlank()).toList();
    }

    private static String q(String value) {
        return "'" + (value == null ? "" : value.replace("'", "'\"'\"'")) + "'";
    }

    private static ChangesView emptyChanges(String agentName, String uid, String sid,
                                            String runId, String message) {
        return new ChangesView(agentName, uid, sid, runId, "EMPTY", false, message, List.of());
    }

    private static WorkspaceCodeReviewViews.FileDiffView missingFileView(
            String agentName, String uid, String sid, String runId, String source,
            String repo, String path, String message) {
        return new WorkspaceCodeReviewViews.FileDiffView(
                agentName, uid, sid, runId, source, repo, path, null, "unchanged",
                "", "", "", 0, 0, false, false, message);
    }

    private record RepoHead(String path, String branch, String sha) {
    }

    private record BaselineRef(String runId, ObjectNode json) {
    }

    private record Blob(String text, boolean binary, boolean truncated) {
    }

    private record RepoDiff(String path, String name, String branch, String baseSha, String headSha,
                            int ahead, boolean pushed, boolean dirty,
                            List<WorkspaceCodeReviewViews.FileChange> files,
                            List<WorkspaceCodeReviewViews.CommitInfo> commits,
                            boolean truncated) {
        WorkspaceCodeReviewViews.RepoChanges toView() {
            return new WorkspaceCodeReviewViews.RepoChanges(
                    name, path, branch, baseSha, headSha, ahead, pushed, dirty, files, commits);
        }
    }

    private static final class LiveSandbox implements AutoCloseable {
        private final Sandbox sandbox;

        private LiveSandbox(Sandbox sandbox) {
            this.sandbox = sandbox;
        }

        Sandbox sandbox() {
            return sandbox;
        }

        @Override
        public void close() {
            try {
                sandbox.shutdown();
            } catch (Exception ignore) {
                // 关闭连接失败不影响读取结果
            }
        }
    }
}

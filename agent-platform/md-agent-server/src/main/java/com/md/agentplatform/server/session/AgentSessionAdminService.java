package com.md.agentplatform.server.session;

import com.md.agentplatform.model.session.response.AgentSessionViews;
import com.md.agentplatform.model.session.response.SessionAggregateRow;
import com.md.agentplatform.model.session.response.SessionRunRow;
import com.md.agentplatform.model.trace.response.AgentRunStatus;
import com.md.agentplatform.model.trace.model.AgentTraceRun;

import com.md.agentplatform.server.state.AgentStateAdminService;
import com.md.agentplatform.server.chat.ChatMessageArchiveService;
import com.md.agentplatform.model.state.response.AgentStateViews;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * 会话视图的管理面：列出会话、看一个会话的执行时间线与记忆。
 *
 * <h2>一、这一层做三件事，都不在 SQL 里做</h2>
 * <ol>
 *   <li><b>筛选</b>：agent / 来源 / 时间窗 / 关键字 / 有没有记忆。前四个都能用 SQL 表达，
 *       第五个不能（记忆在另一个库），所以统一在内存里过一次 —— 理由见
 *       {@link AgentSessionMapper} 的类注释。</li>
 *   <li><b>翻译</b>：状态词表（后端 RUNNING/DONE/ERROR → 前端 running/success/failed）、
 *       派生耗时、把 GROUP_CONCAT 的逗号串切成数组。</li>
 *   <li><b>跨库对齐</b>：把 run 表的 (userId, sessionId) 拼成状态表的 slotId，
 *       再问状态服务"这个会话还有没有记忆"。这是本页唯一横跨两个库的地方。</li>
 * </ol>
 *
 * <h2>二、状态库读不到时，页面必须还能用</h2>
 * 「记忆」只是会话行上的一列标记，而列表的其余内容全在业务库里。状态库连不上时
 * 这里吞掉异常、只记日志、把标记降级成"无记忆" —— 与链路观测的既定原则一致
 * （观测是旁路能力，写不进去不该把业务搞挂）。反过来做的话，一个辅助标记就能让整页 500。
 *
 * <h2>三、写操作只改标题元数据</h2>
 * 会话仍是 run 的聚合结果，不修改底下的执行事实；右键重命名只写
 * {@code md_chat_session_meta}，并要求人工标题永不被异步自动命名覆盖。
 */
@Service
public class AgentSessionAdminService {

    private static final Logger log = LoggerFactory.getLogger(AgentSessionAdminService.class);

    /** 列表的默认 / 最大分页大小。 */
    public static final int DEFAULT_PAGE_SIZE = 20;
    public static final int MAX_PAGE_SIZE = 200;

    /**
     * 详情里最多返回几次执行。
     *
     * <p>会话是只增的：一个跑了一年的定时任务会话完全可能累积几千次 run，
     * 全部返回没有意义，还会把抽屉的渲染拖垮。200 次足够看清"这个会话是怎么演化的"。
     */
    public static final int MAX_RUNS_PER_SESSION = 200;

    private final AgentSessionMapper mapper;
    private final AgentStateAdminService stateService;

    /** 标题表尚未迁移时允许列表与对话继续工作，只是暂时没有自动名称。 */
    @Autowired(required = false)
    private ChatSessionTitleService titles;

    @Autowired(required = false)
    private ChatMessageArchiveService messageArchive;

    @Autowired(required = false)
    private ChatSessionLifecycleService lifecycle;

    public AgentSessionAdminService(AgentSessionMapper mapper, AgentStateAdminService stateService) {
        this.mapper = mapper;
        this.stateService = stateService;
    }

    // ==================================================================================
    // 会话列表
    // ==================================================================================

    /**
     * 会话列表（筛选 + 分页）。
     *
     * @param agentId “被这个 agent 服务过”的会话；null / 空串表示不限
     * @param source  来源筛选，取值见 {@code AgentTraceRun.SOURCE_*}；null / 空串表示不限
     * @param fromMs  时间窗下界，比的是<b>最近一次活动</b>；null 表示不限
     * @param toMs    时间窗上界；null 表示不限
     * @param keyword 同时匹配 userId 与 sessionId 的子串 —— 页面上只有一个输入框，
     *                让用户先选"按哪个字段搜"是没有价值的选择题
     * @param hasState 有没有记忆：TRUE=只看还有记忆的，FALSE=只看已经没有记忆的，null=不限。
     *                它是本层唯一"必须跨库才知道答案"的维度（记忆在 md_agent_state 那个库），
     *                因此只能在内存里过 —— 而且<b>必须在这里过</b>：会话是分页返回的，
     *                让页面自己在当页数据上筛，会让"共 57 个会话"与筛出来的条数互相矛盾，
     *                用户无法判断是筛完了还是没翻完。
     * @param hasSnapshot 是否有可回放的 agent_state 快照：TRUE=返回有快照或最近一次
     *                    run 仍在运行的会话（运行中快照尚未落盘），FALSE=只返回没有快照
     *                    的会话，null=不限。对话页最近会话用 TRUE，会话记录页保持 null。
     */
    public AgentSessionViews.SessionPage list(String agentId, String source, Long fromMs, Long toMs,
                                              String keyword, Boolean hasState, int limit, int offset) {
        return list(agentId, source, fromMs, toMs, keyword, hasState, null, limit, offset);
    }

    public AgentSessionViews.SessionPage list(
            String agentId,
            String source,
            Long fromMs,
            Long toMs,
            String keyword,
            Boolean hasState,
            Boolean hasSnapshot,
            int limit,
            int offset) {
        return list(agentId, source, fromMs, toMs, keyword, hasState, hasSnapshot,
                false, limit, offset);
    }

    public AgentSessionViews.SessionPage list(
            String agentId,
            String source,
            Long fromMs,
            Long toMs,
            String keyword,
            Boolean hasState,
            Boolean hasSnapshot,
            boolean includeArchived,
            int limit,
            int offset) {
        List<SessionAggregateRow> all = mapper.aggregateSessions();
        Map<String, List<String>> memories = memoriesBySlotId();
        Set<String> snapshots = hasSnapshot == null ? Set.of() : snapshotSlots();
        Set<String> archived = includeArchived || lifecycle == null
                ? Set.of() : lifecycle.archivedKeys();

        String agentNeedle = blankToNull(agentId);
        String sourceNeedle = blankToNull(source);
        String needle = keyword == null ? "" : keyword.trim().toLowerCase(Locale.ROOT);

        List<PreparedSession> matched = new ArrayList<>();
        for (SessionAggregateRow row : all) {
            if (archived.contains(ChatSessionTitleService.mapKey(
                    row.getUserId(), row.getSessionId()))) {
                continue;
            }
            List<String> agents = split(row.getAgents());
            List<String> sources = split(row.getSources());
            if (agentNeedle != null && !agents.contains(agentNeedle)) {
                continue;
            }
            if (sourceNeedle != null && !sources.contains(sourceNeedle)) {
                continue;
            }
            /*
             * 时间窗比的是「最近一次活动」，不是"把窗口内那几次挑出来"。
             * 用户的心智是"最近有没有动静"；按"窗口内有跑过"来筛，会让同一条会话
             * 在两次筛选里显示出不同的执行次数（因为聚合值也跟着被裁了），那更容易误解。
             */
            if (fromMs != null && row.getLastMs() < fromMs) {
                continue;
            }
            if (toMs != null && row.getLastMs() > toMs) {
                continue;
            }
            if (!needle.isEmpty()
                    && !contains(row.getUserId(), needle)
                    && !contains(row.getSessionId(), needle)) {
                continue;
            }

            String slotId = AgentStateAdminService.slotId(row.getUserId(), row.getSessionId());
            boolean hasReplayableSnapshot = snapshots.contains(slotId);
            boolean running = AgentTraceRun.STATUS_RUNNING.equalsIgnoreCase(
                    row.getLatestStatus());
            if (hasSnapshot != null) {
                boolean visibleUnderSnapshotRule = Boolean.TRUE.equals(hasSnapshot)
                        ? hasReplayableSnapshot || running
                        : !hasReplayableSnapshot;
                if (!visibleUnderSnapshotRule) {
                    continue;
                }
            }
            List<String> tables = memories.getOrDefault(slotId, List.of());
            boolean remembered = !tables.isEmpty();
            /* 记忆筛选必须放在算出 tables 之后 —— 它是本层唯一要等跨库那一步回来才有答案的维度。 */
            if (hasState != null && hasState != remembered) {
                continue;
            }
            matched.add(new PreparedSession(row, agents, sources, remembered, tables));
        }

        int size = Math.max(1, Math.min(limit <= 0 ? DEFAULT_PAGE_SIZE : limit, MAX_PAGE_SIZE));
        int from = Math.max(0, Math.min(offset, matched.size()));
        int to = Math.min(from + size, matched.size());
        List<PreparedSession> page = matched.subList(from, to);
        Map<String, String> titleBySession = titles == null
                ? Map.of()
                : titleMap(page);
        List<AgentSessionViews.Session> items = page.stream().map(item -> {
            SessionAggregateRow row = item.row();
            return new AgentSessionViews.Session(
                    row.getUserId(), row.getSessionId(), row.getRuns(), row.getFailed(), row.getTokens(),
                    item.agents(), item.sources(), row.getFirstMs(), row.getLastMs(),
                    row.getLatestRunId(),
                    row.getLatestStatus() == null ? null : AgentRunStatus.wire(row.getLatestStatus()),
                    row.getLatestEndedAtMs(),
                    titleBySession.get(ChatSessionTitleService.mapKey(
                            row.getUserId(), row.getSessionId())),
                    item.remembered(), item.tables());
        }).toList();
        return new AgentSessionViews.SessionPage(
                matched.size(), all.size(), items);
    }

    /** 用户右键重命名；人工标题优先级高于自动提炼。 */
    public String renameSession(String userId, String sessionId, String title) {
        if (titles == null) {
            throw new IllegalStateException(
                    "会话标题表尚未初始化，请先执行 chat-session-title-schema-2026-12-18.sql");
        }
        return titles.rename(userId, sessionId, title);
    }

    /**
     * 批量修复无意义标题：仅处理 AUTO 且为空、FAILED、“新会话”或过短的历史会话；
     * 人工标题（例如“跑批二阶段开发”）保持不变。返回异步投递数量，页面随后自动刷新标题。
     */
    public Map<String, Object> regenerateMeaninglessTitles() {
        if (titles == null) {
            throw new IllegalStateException("会话标题服务尚未初始化");
        }
        int scheduled = 0;
        int preserved = 0;
        int noMessage = 0;
        for (SessionAggregateRow row : mapper.aggregateSessions()) {
            ChatSessionTitleService.Meta meta =
                    titles.findMeta(row.getUserId(), row.getSessionId());
            if (meta != null && ChatSessionTitleService.SOURCE_USER.equals(meta.titleSource())) {
                preserved++;
                continue;
            }
            if (ChatSessionTitleService.isMeaningfulTitle(meta)) {
                preserved++;
                continue;
            }
            String first = firstUserMessage(row, split(row.getAgents()));
            if (first == null || first.isBlank()) {
                noMessage++;
                continue;
            }
            if (titles.regenerateAuto(row.getUserId(), row.getSessionId(), first)) {
                scheduled++;
            }
        }
        return Map.of(
                "scheduled", scheduled,
                "preserved", preserved,
                "withoutUserMessage", noMessage);
    }

    /** 历史对话只读追加式归档；模型上下文压缩不会改变这里。 */
    public List<AgentStateViews.Message> archivedMessages(
            String agentName,
            String userId,
            String sessionId,
            int limit,
            String beforeMessageId) {
        if (messageArchive == null) {
            return List.of();
        }
        return messageArchive.messages(agentName, userId, sessionId, limit, beforeMessageId);
    }

    private String firstUserMessage(SessionAggregateRow row, List<String> agents) {
        if (messageArchive != null) {
            try {
                String archived = messageArchive.firstUserMessage(
                        row.getUserId(), row.getSessionId());
                if (archived != null && !archived.isBlank()) {
                    return archived;
                }
            } catch (RuntimeException error) {
                log.warn("[SessionTitle] 读取归档首条消息失败 session={}: {}",
                        row.getSessionId(), error.getMessage());
            }
        }
        String slotId = AgentStateAdminService.slotId(row.getUserId(), row.getSessionId());
        for (String agent : agents) {
            try {
                AgentStateViews.ResolvedTable table = stateService.resolveTable(agent);
                if (table == null || table.tableName() == null || table.tableName().isBlank()) {
                    continue;
                }
                List<AgentStateViews.Message> messages =
                        stateService.messages(table.tableName(), slotId, 500);
                String first = messages.stream()
                        .filter(item -> "USER".equalsIgnoreCase(item.role()))
                        .filter(item -> item.text() != null && !item.text().isBlank())
                        .filter(item -> !"__compaction_summary__".equals(item.messageId()))
                        .min(java.util.Comparator.comparing(
                                item -> item.timestamp() == null ? "" : item.timestamp()))
                        .map(AgentStateViews.Message::text)
                        .orElse(null);
                if (first != null && !first.isBlank()) {
                    return first;
                }
            } catch (RuntimeException error) {
                log.debug("[SessionTitle] 状态库取首条消息失败 agent={} session={}: {}",
                        agent, row.getSessionId(), error.getMessage());
            }
        }
        return null;
    }

    private record PreparedSession(
            SessionAggregateRow row,
            List<String> agents,
            List<String> sources,
            boolean remembered,
            List<String> tables) {
    }

    /** 标题是展示增强，表还没迁移时列表退回“未命名会话”，不能把会话本身打挂。 */
    private Map<String, String> titleMap(List<PreparedSession> page) {
        try {
            return titles.findTitles(page.stream()
                    .map(item -> new ChatSessionTitleService.Key(
                            item.row().getUserId(), item.row().getSessionId()))
                    .toList());
        } catch (RuntimeException error) {
            log.warn("[Session] 读取会话标题失败，降级为未命名会话: {}",
                    error.getClass().getSimpleName());
            return Map.of();
        }
    }

    // ==================================================================================
    // 会话详情
    // ==================================================================================

    /**
     * 一个会话的执行时间线 + 记忆清单。
     *
     * <p>为什么把两者放在同一个响应里：页面上它们是同一个抽屉的两块内容，
     * 分两个接口只会让"打开抽屉"变成两次往返 + 两次 loading 状态。
     *
     * <p>{@code userId} 允许为 null（库里有 user_id 为 NULL 的会话），
     * 查询用 NULL 安全等值，见 {@link AgentSessionMapper#listRuns}。
     */
    public AgentSessionViews.SessionDetail detail(String userId, String sessionId) {
        String user = blankToNull(userId);

        List<AgentSessionViews.SessionRun> runs = new ArrayList<>();
        for (SessionRunRow row : mapper.listRuns(user, sessionId, MAX_RUNS_PER_SESSION)) {
            runs.add(toView(row));
        }

        List<AgentSessionViews.StateTable> states = new ArrayList<>();
        try {
            for (AgentStateViews.SessionStateRow row : stateService.sessionStates(user, sessionId)) {
                states.add(new AgentSessionViews.StateTable(
                        row.tableName(), row.agentName(), row.rows(), row.bytes(), row.updatedAt()));
            }
        } catch (RuntimeException e) {
            log.warn("[Session] 状态库读取失败，本次详情不带记忆清单 user={} session={}", user, sessionId, e);
        }

        return new AgentSessionViews.SessionDetail(user, sessionId, runs, states);
    }

    // ==================================================================================
    // 内部
    // ==================================================================================

    /**
     * slotId → 状态表清单；状态库读不到时返回空 Map 而不是抛出去。
     *
     * <p>典型失败是状态库名配错、或那个库还没建出来（框架首次使用时才建表）。
     * 这两种情况下页面该显示的是"没有记忆"，而不是一整页红色错误 —— 列表本身是好的。
     */
    private Map<String, List<String>> memoriesBySlotId() {
        try {
            return stateService.slotTables();
        } catch (RuntimeException e) {
            log.warn("[Session] 状态库读取失败，本次列表不带「记忆」标记", e);
            return Map.of();
        }
    }

    private Set<String> snapshotSlots() {
        try {
            return stateService.snapshotSlotIds();
        } catch (RuntimeException e) {
            log.warn("[Session] 状态库读取失败，按无快照处理", e);
            return Set.of();
        }
    }

    /**
     * 映射行 → 输出行：翻译状态词表、算耗时。
     *
     * <p>耗时对"进行中"的 run 是「至今耗时」（与链路列表口径一致）：
     * {@code ended_at_ms} 为 null 时取当前时刻，而不是 0 —— 后者会让页面显示"耗时 0ms"，
     * 看起来像"瞬间跑完了"，而事实正相反。
     */
    private static AgentSessionViews.SessionRun toView(SessionRunRow row) {
        long end = row.getEndedAtMs() == null ? System.currentTimeMillis() : row.getEndedAtMs();
        return new AgentSessionViews.SessionRun(
                row.getRunId(),
                row.getAgentId(),
                row.getAgentKind(),
                row.getSource(),
                AgentRunStatus.wire(row.getStatus()),
                AgentRunStatus.tone(row.getStatus()),
                Math.max(0L, end - row.getStartedAtMs()),
                row.getTokens(),
                row.getStartedAtMs(),
                row.getError());
    }

    /**
     * {@code GROUP_CONCAT} 出来的逗号分隔串 → 列表；null / 空串 → 空列表。
     *
     * <p>去重交给 SQL（{@code DISTINCT}），这里只负责切分与去空。不再排序一遍：
     * SQL 里已经 {@code ORDER BY}，在 Java 再排一次只会让"顺序由谁决定"多出一个答案。
     */
    private static List<String> split(String joined) {
        if (joined == null || joined.isBlank()) {
            return List.of();
        }
        List<String> parts = new ArrayList<>();
        for (String part : joined.split(",")) {
            String trimmed = part.trim();
            if (!trimmed.isEmpty()) {
                parts.add(trimmed);
            }
        }
        return List.copyOf(parts);
    }

    private static String blankToNull(String value) {
        return value == null || value.isBlank() ? null : value.trim();
    }

    private static boolean contains(String value, String needle) {
        return value != null && value.toLowerCase(Locale.ROOT).contains(needle);
    }
}

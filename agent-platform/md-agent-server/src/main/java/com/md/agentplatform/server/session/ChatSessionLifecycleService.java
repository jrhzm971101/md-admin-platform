package com.md.agentplatform.server.session;

import com.md.agentplatform.model.session.response.AgentSessionViews;
import com.md.agentplatform.model.state.response.AgentStateViews;
import com.md.agentplatform.server.artifact.ArtifactService;
import com.md.agentplatform.server.chat.ChatAttachmentArchiveService;
import com.md.agentplatform.server.state.AgentStateAdminService;
import com.md.agentplatform.server.trace.AgentTraceRegistry;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.dao.DataAccessException;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.web.server.ResponseStatusException;

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

/** 会话归档与硬删除：生命周期元数据独立于 run 聚合。 */
@Service
public class ChatSessionLifecycleService {

    private static final Logger log = LoggerFactory.getLogger(ChatSessionLifecycleService.class);
    private static final String ACTIVE_STATUSES =
            "('RUNNING','WAITING_APPROVAL','CANCEL_REQUESTED')";

    private final JdbcTemplate jdbc;
    private final AgentSessionMapper sessions;
    private final AgentStateAdminService stateService;
    private final AgentTraceRegistry traceRegistry;
    private final ArtifactService artifacts;
    private final ChatAttachmentArchiveService attachments;

    public ChatSessionLifecycleService(
            JdbcTemplate jdbc,
            AgentSessionMapper sessions,
            AgentStateAdminService stateService,
            AgentTraceRegistry traceRegistry,
            ArtifactService artifacts,
            ChatAttachmentArchiveService attachments) {
        this.jdbc = jdbc;
        this.sessions = sessions;
        this.stateService = stateService;
        this.traceRegistry = traceRegistry;
        this.artifacts = artifacts;
        this.attachments = attachments;
    }

    /** 已归档会话的 mapKey 集合；表未迁移时降级为未归档，不能把会话列表打挂。 */
    public Set<String> archivedKeys() {
        try {
            LinkedHashSet<String> keys = new LinkedHashSet<>();
            jdbc.query(
                    "SELECT owner_id, session_id FROM md_chat_session_lifecycle"
                            + " WHERE archived_at_ms IS NOT NULL",
                    rs -> {
                        keys.add(ChatSessionTitleService.mapKey(
                                rs.getString("owner_id"), rs.getString("session_id")));
                    });
            return keys;
        } catch (DataAccessException error) {
            log.warn("[SessionLifecycle] 读取归档状态失败，按未归档处理: {}",
                    error.getMessage());
            return Set.of();
        }
    }

    public AgentSessionViews.LifecycleView archive(
            String userId, String sessionId, String actor) {
        String session = requiredSession(sessionId);
        String user = user(userId);
        requireSessionExists(userId, session);
        requireNotRunning(userId, session);
        long now = System.currentTimeMillis();
        String by = actor == null || actor.isBlank() ? "console" : actor.trim();
        jdbc.update(
                "INSERT INTO md_chat_session_lifecycle"
                        + " (owner_id, session_id, archived_at_ms, archived_by, updated_at_ms)"
                        + " VALUES (?, ?, ?, ?, ?)"
                        + " ON DUPLICATE KEY UPDATE archived_at_ms = VALUES(archived_at_ms),"
                        + " archived_by = VALUES(archived_by), updated_at_ms = VALUES(updated_at_ms)",
                user, session, now, by, now);
        return new AgentSessionViews.LifecycleView(userId, session, true, now, by);
    }

    public AgentSessionViews.LifecycleView unarchive(String userId, String sessionId) {
        String session = requiredSession(sessionId);
        String user = user(userId);
        jdbc.update(
                "UPDATE md_chat_session_lifecycle"
                        + " SET archived_at_ms = NULL, archived_by = NULL, updated_at_ms = ?"
                        + " WHERE owner_id = ? AND session_id = ?",
                System.currentTimeMillis(), user, session);
        return new AgentSessionViews.LifecycleView(userId, session, false, null, null);
    }

    public AgentSessionViews.LifecycleView status(String userId, String sessionId) {
        List<AgentSessionViews.LifecycleView> rows = jdbc.query(
                "SELECT archived_at_ms, archived_by FROM md_chat_session_lifecycle"
                        + " WHERE owner_id = ? AND session_id = ?",
                (rs, rowNum) -> {
                    long archived = rs.getLong("archived_at_ms");
                    Long archivedAt = rs.wasNull() ? null : archived;
                    return new AgentSessionViews.LifecycleView(
                            userId, sessionId, archivedAt != null,
                            archivedAt, rs.getString("archived_by"));
                },
                user(userId), sessionId);
        return rows.isEmpty()
                ? new AgentSessionViews.LifecycleView(userId, sessionId, false, null, null)
                : rows.get(0);
    }

    /**
     * 删除会话及其全部派生事实：run/trace、执行状态、归档消息、附件、Artifact、
     * AgentState 槽位和生命周期元数据。正在运行的会话拒绝删除。
     */
    @Transactional
    public AgentSessionViews.DeleteResult delete(String userId, String sessionId) {
        String session = requiredSession(sessionId);
        requireSessionExists(userId, session);
        requireNotRunning(userId, session);

        List<String> runIds = runClosure(userId, session);
        int stateRows = deleteStates(userId, session);
        int attachments = deleteAttachmentObjects(userId, session);
        int artifactsDeleted = deleteArtifacts(userId, session);

        int confirmations = deleteByRunIds("md_agent_confirmation", runIds);
        int turnMessages = deleteByRunIds("md_chat_turn_message", runIds);
        int events = deleteByRunIds("md_agent_run_event", runIds);
        int executions = deleteByRunIds("md_agent_run_execution", runIds);
        int turnRows = deleteConversationArtifacts(userId, session);
        int messages = jdbc.update(
                "DELETE FROM md_chat_archive_message WHERE owner_id = ? AND session_id = ?",
                user(userId), session);
        int meta = jdbc.update(
                "DELETE FROM md_chat_session_meta WHERE owner_id = ? AND session_id = ?",
                user(userId), session);
        int lifecycle = jdbc.update(
                "DELETE FROM md_chat_session_lifecycle WHERE owner_id = ? AND session_id = ?",
                user(userId), session);
        int runs = deleteByRunIds("md_agent_run", runIds);

        afterCommit(() -> traceRegistry.removeRuns(runIds));
        log.info("[SessionLifecycle] 删除会话 user={} session={} runs={} events={} states={}"
                        + " messages={} attachments={} artifacts={} confirmations={} turnMessages={}"
                        + " turns={} meta={} lifecycle={}",
                userId, session, runs, events, stateRows, messages, attachments,
                artifactsDeleted, confirmations, turnMessages, turnRows, meta, lifecycle);
        return new AgentSessionViews.DeleteResult(
                userId, session, true, runs, events, executions, turnRows, messages,
                stateRows, artifactsDeleted);
    }

    private int deleteStates(String userId, String sessionId) {
        String slotId = AgentStateAdminService.slotId(userId, sessionId);
        if (slotId == null) {
            return 0;
        }
        int deleted = 0;
        try {
            for (AgentStateViews.SessionStateRow row
                    : stateService.sessionStates(userId, sessionId)) {
                try {
                    deleted += stateService.deleteSession(row.tableName(), slotId);
                } catch (RuntimeException error) {
                    log.warn("[SessionLifecycle] 删除状态槽位失败 table={} slot={}: {}",
                            row.tableName(), slotId, error.getMessage());
                }
            }
        } catch (RuntimeException error) {
            log.warn("[SessionLifecycle] 查询状态槽位失败 user={} session={}: {}",
                    userId, sessionId, error.getMessage());
        }
        return deleted;
    }

    private int deleteAttachmentObjects(String userId, String sessionId) {
        return attachments.deleteSession(user(userId), sessionId);
    }

    private int deleteArtifacts(String userId, String sessionId) {
        return artifacts.deleteSessionArtifacts(user(userId), sessionId);
    }

    private int deleteConversationArtifacts(String userId, String sessionId) {
        jdbc.update(
                "DELETE t FROM md_chat_turn_message t"
                        + " JOIN md_chat_archive_turn a ON a.turn_id = t.turn_id"
                        + " WHERE a.owner_id = ? AND a.session_id = ?",
                user(userId), sessionId);
        return jdbc.update(
                "DELETE FROM md_chat_archive_turn WHERE owner_id = ? AND session_id = ?",
                user(userId), sessionId);
    }

    private int deleteByRunIds(String table, List<String> runIds) {
        int deleted = 0;
        for (int from = 0; from < runIds.size(); from += 200) {
            List<String> slice = runIds.subList(from, Math.min(runIds.size(), from + 200));
            String marks = String.join(",", Collections.nCopies(slice.size(), "?"));
            deleted += jdbc.update(
                    "DELETE FROM " + table + " WHERE run_id IN (" + marks + ")",
                    slice.toArray());
        }
        return deleted;
    }

    private List<String> runClosure(String userId, String sessionId) {
        List<String> roots = jdbc.query(
                "SELECT run_id FROM md_agent_run WHERE user_id <=> ? AND session_id = ?",
                (rs, rowNum) -> rs.getString(1),
                dbUser(userId), sessionId);
        LinkedHashSet<String> all = new LinkedHashSet<>(roots);
        List<String> frontier = new ArrayList<>(roots);
        while (!frontier.isEmpty()) {
            List<String> next = new ArrayList<>();
            for (int from = 0; from < frontier.size(); from += 200) {
                List<String> slice = frontier.subList(
                        from, Math.min(frontier.size(), from + 200));
                String marks = String.join(",", Collections.nCopies(slice.size(), "?"));
                List<String> children = jdbc.query(
                        "SELECT run_id FROM md_agent_run WHERE parent_run_id IN (" + marks + ")",
                        (rs, rowNum) -> rs.getString(1),
                        slice.toArray());
                for (String child : children) {
                    if (all.add(child)) {
                        next.add(child);
                    }
                }
            }
            frontier = next;
        }
        return List.copyOf(all);
    }

    private void requireSessionExists(String userId, String sessionId) {
        Integer count = jdbc.queryForObject(
                "SELECT COUNT(*) FROM md_agent_run"
                        + " WHERE user_id <=> ? AND session_id = ?",
                Integer.class, dbUser(userId), sessionId);
        if (count == null || count == 0) {
            throw new ResponseStatusException(
                    HttpStatus.NOT_FOUND, "会话不存在: " + sessionId);
        }
    }

    private void requireNotRunning(String userId, String sessionId) {
        Integer active = jdbc.queryForObject(
                "SELECT COUNT(*) FROM md_agent_run_execution"
                        + " WHERE user_id <=> ? AND session_id = ? AND status IN "
                        + ACTIVE_STATUSES,
                Integer.class, dbUser(userId), sessionId);
        if (active != null && active > 0) {
            throw new ResponseStatusException(
                    HttpStatus.CONFLICT, "会话正在运行，请先停止或等待结束后再操作");
        }
    }

    private static String requiredSession(String sessionId) {
        if (sessionId == null || sessionId.isBlank()) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "sessionId 不能为空");
        }
        return sessionId.trim();
    }

    private static String user(String value) {
        return value == null || value.isBlank() ? "" : value.trim();
    }

    private static String dbUser(String value) {
        return value == null || value.isBlank() ? null : value.trim();
    }

    private static void afterCommit(Runnable action) {
        if (TransactionSynchronizationManager.isSynchronizationActive()) {
            TransactionSynchronizationManager.registerSynchronization(
                    new TransactionSynchronization() {
                        @Override
                        public void afterCommit() {
                            action.run();
                        }
                    });
            return;
        }
        action.run();
    }
}

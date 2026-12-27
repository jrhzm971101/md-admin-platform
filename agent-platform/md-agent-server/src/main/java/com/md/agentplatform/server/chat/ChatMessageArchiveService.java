package com.md.agentplatform.server.chat;

import com.md.agentplatform.model.chat.request.ChatContentPart;
import com.md.agentplatform.model.state.response.AgentStateViews;
import com.md.agentplatform.server.state.AgentStateAdminService;
import org.springframework.beans.factory.annotation.Autowired;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;

/**
 * 用户可见对话的追加式归档。
 *
 * <p>它和 {@code AgentState.context} 刻意不等价：本类只保存用户输入、最终交付回答和旧数据
 * 迁移所需的可见消息；思考、工具结果、子 Agent 全文、压缩摘要都留在模型上下文中。
 */
@Service
public class ChatMessageArchiveService {

    private static final Logger log = LoggerFactory.getLogger(ChatMessageArchiveService.class);

    private final JdbcTemplate jdbc;
    private final AgentStateAdminService stateService;

    @Autowired(required = false)
    private ChatAttachmentArchiveService attachmentArchive;

    public ChatMessageArchiveService(JdbcTemplate jdbc, AgentStateAdminService stateService) {
        this.jdbc = jdbc;
        this.stateService = stateService;
    }

    @Transactional
    public void beginTurn(
            String turnId,
            String agentName,
            String ownerId,
            String sessionId,
            String runId,
            String userText,
            String contextMessageId) {
        beginTurn(turnId, agentName, ownerId, sessionId, runId, userText, contextMessageId, List.of());
    }

    @Transactional
    public void beginTurn(
            String turnId,
            String agentName,
            String ownerId,
            String sessionId,
            String runId,
            String userText,
            String contextMessageId,
            List<ChatContentPart> attachmentParts) {
        Integer exists = jdbc.queryForObject(
                "SELECT COUNT(*) FROM md_chat_archive_turn WHERE turn_id = ?",
                Integer.class,
                turnId);
        if (exists != null && exists > 0) {
            return;
        }
        backfillLegacyIfNeeded(agentName, ownerId, sessionId, turnId);
        long now = System.currentTimeMillis();
        jdbc.update(
                "INSERT INTO md_chat_archive_turn"
                        + " (turn_id, agent_name, owner_id, session_id, status,"
                        + " first_run_id, latest_run_id, created_at_ms, updated_at_ms)"
                        + " VALUES (?, ?, ?, ?, 'RUNNING', ?, ?, ?, ?)",
                turnId, agentName, owner(ownerId), sessionId, runId, runId, now, now);
        String userMessageId = messageId("u:" + turnId);
        insertMessage(
                userMessageId,
                turnId, agentName, ownerId, sessionId,
                "USER", "USER_INPUT", userText == null ? "" : userText,
                "TEXT", runId, contextMessageId, now);
        if (attachmentArchive != null && attachmentParts != null && !attachmentParts.isEmpty()) {
            attachmentArchive.archiveUserParts(userMessageId, ownerId, sessionId, attachmentParts);
        }
    }

    /**
     * 在向页面发送 final/done 之前提交。唯一键保证同 Turn 重试不会生成两条最终回答。
     */
    @Transactional
    public void completeTurn(
            String turnId,
            String agentName,
            String ownerId,
            String sessionId,
            String runId,
            String finalText,
            String contextMessageId) {
        long now = System.currentTimeMillis();
        insertMessage(
                messageId("a:" + turnId),
                turnId, agentName, ownerId, sessionId,
                "ASSISTANT", "FINAL_ANSWER", finalText,
                "MARKDOWN", runId, contextMessageId, now);
        jdbc.update(
                "UPDATE md_chat_archive_turn SET status = 'COMPLETED',"
                        + " latest_run_id = ?, updated_at_ms = ? WHERE turn_id = ?",
                runId, now, turnId);
    }

    public void finishTurn(String turnId, String runId, String status) {
        if (turnId == null || turnId.isBlank()) {
            return;
        }
        try {
            jdbc.update(
                    "UPDATE md_chat_archive_turn SET status = ?, latest_run_id = ?,"
                            + " updated_at_ms = ? WHERE turn_id = ?"
                            + " AND status IN ('RUNNING', 'WAITING')",
                    status, runId, System.currentTimeMillis(), turnId);
        } catch (RuntimeException error) {
            log.warn("[ChatArchive] 更新 Turn 终态失败 turn={} status={} err={}",
                    turnId, status, error.getClass().getSimpleName());
        }
    }

    public void markWaiting(String turnId, String runId) {
        try {
            jdbc.update(
                    "UPDATE md_chat_archive_turn SET status = 'WAITING', latest_run_id = ?,"
                            + " updated_at_ms = ? WHERE turn_id = ?",
                    runId, System.currentTimeMillis(), turnId);
        } catch (RuntimeException error) {
            log.warn("[ChatArchive] 标记等待确认失败 turn={} err={}",
                    turnId, error.getClass().getSimpleName());
        }
    }

    /**
     * 按归档游标读取一页，返回时恢复为时间正序。归档为空时返回空，让旧会话回落到状态上下文。
     */
    public List<AgentStateViews.Message> messages(
            String agentName,
            String ownerId,
            String sessionId,
            int limit,
            String beforeMessageId) {
        if (blank(sessionId)) {
            return List.of();
        }
        int cap = Math.max(1, Math.min(limit <= 0 ? 100 : limit, 500));
        String owner = owner(ownerId);
        Long before = null;
        if (!blank(beforeMessageId)) {
            List<Long> ids = jdbc.query(
                    "SELECT archive_id FROM md_chat_archive_message"
                            + " WHERE message_id = ? AND agent_name = ? AND owner_id = ? AND session_id = ?",
                    (rs, rowNum) -> rs.getLong(1),
                    beforeMessageId.trim(), agentName, owner, sessionId);
            if (ids.isEmpty()) {
                return List.of();
            }
            before = ids.get(0);
        }

        List<RawMessage> rawRows = before == null
                ? jdbc.query(
                        "SELECT message_id, turn_id, role, content, created_at_ms"
                                + " FROM md_chat_archive_message"
                                + " WHERE agent_name = ? AND owner_id = ? AND session_id = ?"
                                + " ORDER BY archive_id DESC LIMIT " + cap,
                        (rs, rowNum) -> rawMessage(rs),
                        agentName, owner, sessionId)
                : jdbc.query(
                        "SELECT message_id, turn_id, role, content, created_at_ms"
                                + " FROM md_chat_archive_message"
                                + " WHERE agent_name = ? AND owner_id = ? AND session_id = ?"
                                + " AND archive_id < ? ORDER BY archive_id DESC LIMIT " + cap,
                        (rs, rowNum) -> rawMessage(rs),
                        agentName, owner, sessionId, before);
        Collections.reverse(rawRows);
        Map<String, List<AgentStateViews.Message.Attachment>> attachments =
                attachmentArchive == null
                        ? Map.of()
                        : attachmentArchive.byMessageIds(
                                rawRows.stream().map(RawMessage::messageId).toList());
        return rawRows.stream()
                .map(row -> new AgentStateViews.Message(
                        row.role(),
                        row.content(),
                        "",
                        List.of(),
                        Instant.ofEpochMilli(row.createdAtMs()).toString(),
                        row.messageId(),
                        row.turnId(),
                        attachments.getOrDefault(row.messageId(), List.of())))
                .toList();
    }

    /** 标题重建使用：读取会话最早的一条真实用户输入。 */
    public String firstUserMessage(String ownerId, String sessionId) {
        if (blank(sessionId)) {
            return null;
        }
        List<String> rows = jdbc.query(
                "SELECT content FROM md_chat_archive_message"
                        + " WHERE owner_id = ? AND session_id = ? AND role = 'USER'"
                        + " ORDER BY archive_id LIMIT 1",
                (rs, rowNum) -> rs.getString(1),
                owner(ownerId), sessionId);
        return rows.isEmpty() ? null : rows.get(0);
    }

    private RawMessage rawMessage(java.sql.ResultSet rs) throws java.sql.SQLException {
        return new RawMessage(
                rs.getString("message_id"),
                rs.getString("turn_id"),
                rs.getString("role"),
                rs.getString("content"),
                rs.getLong("created_at_ms"));
    }

    /**
     * 旧会话第一次继续时，把当前尚未被压缩掉的可见尾部搬进归档。
     * 该迁移只发生一次，不复制工具结果和 synthetic 消息。
     */
    private void backfillLegacyIfNeeded(
            String agentName,
            String ownerId,
            String sessionId,
            String currentTurnId) {
        Integer count = jdbc.queryForObject(
                "SELECT COUNT(*) FROM md_chat_archive_message"
                        + " WHERE agent_name = ? AND owner_id = ? AND session_id = ?",
                Integer.class,
                agentName, owner(ownerId), sessionId);
        if (count != null && count > 0) {
            return;
        }
        try {
            AgentStateViews.ResolvedTable table = stateService.resolveTable(agentName);
            if (table == null || table.tableName() == null || table.tableName().isBlank()) {
                return;
            }
            String slotId = AgentStateAdminService.slotId(ownerId, sessionId);
            if (slotId == null) {
                return;
            }
            List<AgentStateViews.Message> legacy = stateService.messages(table.tableName(), slotId, 500);
            for (AgentStateViews.Message message : legacy) {
                String role = message.role() == null ? "" : message.role().toUpperCase();
                if (!"USER".equals(role) && !"ASSISTANT".equals(role)) {
                    continue;
                }
                boolean hasText = message.text() != null && !message.text().isBlank();
                boolean hasAttachments = message.attachments() != null
                        && !message.attachments().isEmpty();
                if (!hasText && !hasAttachments) {
                    continue;
                }
                long created = parseTimestamp(message.timestamp());
                String kind = "USER".equals(role) ? "LEGACY_USER" : "LEGACY_ASSISTANT";
                String id = messageId("legacy|" + agentName + "|" + owner(ownerId) + "|"
                        + sessionId + "|" + message.messageId() + "|" + created + "|" + role);
                jdbc.update(
                        "INSERT IGNORE INTO md_chat_archive_message"
                                + " (message_id, turn_id, agent_name, owner_id, session_id, role, kind,"
                                + " content, content_format, run_id, context_message_id, created_at_ms)"
                                + " VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, NULL, ?, ?)",
                        id,
                        blank(message.turnId()) ? null : message.turnId(),
                        agentName, owner(ownerId), sessionId, role, kind,
                        message.text(), "USER".equals(role) ? "TEXT" : "MARKDOWN",
                        message.messageId(), created);
                if (attachmentArchive != null && hasAttachments) {
                    List<ChatContentPart> attachments = message.attachments().stream()
                            .filter(java.util.Objects::nonNull)
                            .filter(item -> item.url() != null && item.url().startsWith("data:"))
                            .map(item -> new ChatContentPart(
                                    item.id(),
                                    item.type(),
                                    null,
                                    item.name(),
                                    item.mimeType(),
                                    dataUrlPayload(item.url()),
                                    item.sizeBytes()))
                            .toList();
                    if (!attachments.isEmpty()) {
                        attachmentArchive.archiveUserParts(
                                id, ownerId, sessionId, attachments);
                    }
                }
            }
        } catch (RuntimeException error) {
            log.warn("[ChatArchive] 旧会话可见消息迁移失败 agent={} session={} err={}",
                    agentName, sessionId, error.getClass().getSimpleName());
        }
    }

    private void insertMessage(
            String messageId,
            String turnId,
            String agentName,
            String ownerId,
            String sessionId,
            String role,
            String kind,
            String content,
            String format,
            String runId,
            String contextMessageId,
            long createdAtMs) {
        jdbc.update(
                "INSERT IGNORE INTO md_chat_archive_message"
                        + " (message_id, turn_id, agent_name, owner_id, session_id, role, kind,"
                        + " content, content_format, run_id, context_message_id, created_at_ms)"
                        + " VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)",
                messageId, turnId, agentName, owner(ownerId), sessionId, role, kind,
                content == null ? "" : content, format, runId, contextMessageId, createdAtMs);
    }

    private static String messageId(String source) {
        try {
            byte[] digest = MessageDigest.getInstance("SHA-256")
                    .digest(source.getBytes(StandardCharsets.UTF_8));
            return "arc-" + HexFormat.of().formatHex(digest);
        } catch (Exception error) {
            throw new IllegalStateException("Cannot create archive message id", error);
        }
    }

    private static long parseTimestamp(String raw) {
        if (raw == null || raw.isBlank()) {
            return System.currentTimeMillis();
        }
        try {
            return Instant.parse(raw).toEpochMilli();
        } catch (Exception ignored) {
            try {
                return Long.parseLong(raw);
            } catch (Exception ignoredAgain) {
                return System.currentTimeMillis();
            }
        }
    }

    private static String owner(String value) {
        return value == null || value.isBlank() ? "" : value.trim();
    }

    private static boolean blank(String value) {
        return value == null || value.isBlank();
    }

    private static String dataUrlPayload(String value) {
        int comma = value == null ? -1 : value.indexOf(',');
        return comma >= 0 ? value.substring(comma + 1) : "";
    }

    private record RawMessage(
            String messageId,
            String turnId,
            String role,
            String content,
            long createdAtMs) {
    }
}

package com.md.agentplatform.server.session;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.beans.factory.annotation.Autowired;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 会话标题：首次输入自动提炼，用户重命名后永久优先。
 *
 * <p>标题只存元数据，不复制消息；它也不参与记忆或路由，所有读写都以
 * {@code (owner_id, session_id)} 定位。
 */
@Service
public class ChatSessionTitleService {

    public static final String SOURCE_AUTO = "AUTO";
    public static final String SOURCE_USER = "USER";
    public static final String STATUS_PENDING = "PENDING";
    public static final String STATUS_READY = "READY";
    public static final String STATUS_FAILED = "FAILED";
    public static final String PLACEHOLDER_TITLE = "新会话";
    private static final int USER_MAX_CHARS = 60;

    private final JdbcTemplate jdbc;

    @Autowired(required = false)
    private AsyncChatSessionTitleGenerator generator;

    public ChatSessionTitleService(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    /**
     * 只负责“立刻可用的名称 + 投递异步任务”。
     * LLM 调用绝不在对话请求线程里发生；已有标题的会话也不会重复生成。
     */
    public void ensureAutoTitle(String userId, String sessionId, String firstMessage) {
        if (blank(sessionId)) {
            return;
        }
        long now = System.currentTimeMillis();
        try {
            int inserted = jdbc.update(
                    "INSERT INTO md_chat_session_meta"
                            + " (owner_id, session_id, title, title_source, title_status,"
                            + " created_at_ms, updated_at_ms)"
                            + " VALUES (?, ?, ?, ?, ?, ?, ?)",
                    ownerKey(userId),
                    sessionId.trim(),
                    PLACEHOLDER_TITLE,
                    SOURCE_AUTO,
                    STATUS_PENDING,
                    now,
                    now);
            if (inserted == 1 && generator != null) {
                generator.generate(userId, sessionId.trim(), firstMessage);
            }
        } catch (org.springframework.dao.DuplicateKeyException ignored) {
            // 会话已经有标题记录；异步生成只允许发生一次。
        } catch (org.springframework.dao.DataAccessException error) {
            // 标题迁移尚未完成不能阻断真实对话；前端会按旧数据回退为“未命名会话”。
        }
    }

    /**
     * 重新生成自动标题。人工标题（title_source=USER）永不覆盖；先重置为 PENDING，
     * 再复用首次命名的异步链路，避免维护两套生成逻辑。
     */
    public boolean regenerateAuto(String userId, String sessionId, String firstMessage) {
        if (blank(sessionId) || firstMessage == null || firstMessage.isBlank()) {
            return false;
        }
        Meta meta = findMeta(userId, sessionId);
        if (meta != null && SOURCE_USER.equals(meta.titleSource())) {
            return false;
        }
        long now = System.currentTimeMillis();
        jdbc.update(
                "INSERT INTO md_chat_session_meta"
                        + " (owner_id, session_id, title, title_source, title_status,"
                        + " created_at_ms, updated_at_ms)"
                        + " VALUES (?, ?, ?, ?, ?, ?, ?)"
                        + " ON DUPLICATE KEY UPDATE title = VALUES(title),"
                        + " title_source = VALUES(title_source), title_status = VALUES(title_status),"
                        + " updated_at_ms = VALUES(updated_at_ms)",
                ownerKey(userId), sessionId.trim(), PLACEHOLDER_TITLE,
                SOURCE_AUTO, STATUS_PENDING, now, now);
        if (generator != null) {
            generator.generate(userId, sessionId.trim(), firstMessage);
        }
        return true;
    }

    public Meta findMeta(String userId, String sessionId) {
        if (blank(sessionId)) {
            return null;
        }
        List<Meta> rows = jdbc.query(
                "SELECT title, title_source, title_status FROM md_chat_session_meta"
                        + " WHERE owner_id = ? AND session_id = ?",
                (rs, rowNum) -> new Meta(
                        rs.getString("title"),
                        rs.getString("title_source"),
                        rs.getString("title_status")),
                ownerKey(userId), sessionId.trim());
        return rows.isEmpty() ? null : rows.get(0);
    }

    public static boolean isMeaningfulTitle(Meta meta) {
        if (meta == null || !STATUS_READY.equals(meta.titleStatus())) {
            return false;
        }
        String title = meta.title() == null ? "" : meta.title().trim();
        if (title.isEmpty() || PLACEHOLDER_TITLE.equals(title) || "未命名会话".equals(title)) {
            return false;
        }
        return title.codePointCount(0, title.length()) >= 4;
    }

    public String rename(String userId, String sessionId, String requestedTitle) {
        if (blank(sessionId)) {
            throw new IllegalArgumentException("sessionId 不能为空");
        }
        String title = normalizeUserTitle(requestedTitle);
        long now = System.currentTimeMillis();
        jdbc.update(
                "INSERT INTO md_chat_session_meta"
                        + " (owner_id, session_id, title, title_source, title_status,"
                        + " created_at_ms, updated_at_ms)"
                        + " VALUES (?, ?, ?, ?, ?, ?, ?)"
                        + " ON DUPLICATE KEY UPDATE title = VALUES(title),"
                        + " title_source = VALUES(title_source), title_status = VALUES(title_status),"
                        + " updated_at_ms = VALUES(updated_at_ms)",
                ownerKey(userId),
                sessionId.trim(),
                title,
                SOURCE_USER,
                STATUS_READY,
                now,
                now);
        return title;
    }

    public String findTitle(String userId, String sessionId) {
        if (blank(sessionId)) {
            return null;
        }
        List<String> rows = jdbc.query(
                "SELECT title FROM md_chat_session_meta WHERE owner_id = ? AND session_id = ?",
                (rs, rowNum) -> rs.getString(1),
                ownerKey(userId),
                sessionId.trim());
        return rows.isEmpty() ? null : rows.get(0);
    }

    /** 列表批量取标题，避免每行一次 SQL。 */
    public Map<String, String> findTitles(List<Key> keys) {
        if (keys == null || keys.isEmpty()) {
            return Map.of();
        }
        List<Key> unique = keys.stream()
                .filter(key -> !blank(key.sessionId()))
                .distinct()
                .limit(200)
                .toList();
        if (unique.isEmpty()) {
            return Map.of();
        }
        String conditions = String.join(" OR ",
                java.util.Collections.nCopies(unique.size(), "(owner_id = ? AND session_id = ?)"));
        Object[] args = new Object[unique.size() * 2];
        for (int i = 0; i < unique.size(); i++) {
            args[i * 2] = ownerKey(unique.get(i).userId());
            args[i * 2 + 1] = unique.get(i).sessionId().trim();
        }
        Map<String, String> result = new LinkedHashMap<>();
        jdbc.query(
                "SELECT owner_id, session_id, title FROM md_chat_session_meta"
                        + " WHERE " + conditions,
                rs -> {
                    result.put(
                            mapKey(rs.getString("owner_id"), rs.getString("session_id")),
                            rs.getString("title"));
                },
                args);
        return result;
    }

    public static String mapKey(String ownerId, String sessionId) {
        return ownerKey(ownerId) + "\u0000" + (sessionId == null ? "" : sessionId.trim());
    }

    static String normalizeUserTitle(String raw) {
        String title = raw == null ? "" : raw
                .replaceAll("[\\p{Cntrl}\\r\\n]+", " ")
                .replaceAll("\\s+", " ")
                .trim();
        if (title.isEmpty()) {
            throw new IllegalArgumentException("会话名称不能为空");
        }
        return clip(title, USER_MAX_CHARS);
    }

    static String clip(String value, int maxChars) {
        int codePoints = value.codePointCount(0, value.length());
        if (codePoints <= maxChars) {
            return value;
        }
        int end = value.offsetByCodePoints(0, maxChars);
        return value.substring(0, end).stripTrailing() + "…";
    }

    private static String ownerKey(String userId) {
        return blank(userId) ? "" : userId.trim();
    }

    private static boolean blank(String value) {
        return value == null || value.isBlank();
    }

    public record Key(String userId, String sessionId) {
    }

    public record Meta(String title, String titleSource, String titleStatus) {
    }
}

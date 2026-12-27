package com.md.agentplatform.server.chat;

import com.md.agentplatform.model.chat.request.ChatContentPart;
import com.md.agentplatform.model.state.response.AgentStateViews;
import com.md.agentplatform.server.config.ChatAttachmentProperties;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.Base64;
import java.util.Collection;
import java.util.Collections;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * 用户对话附件的持久化归档。
 *
 * <p>图片/文档正文写 TOS，MySQL 只保存对象 key 和展示元数据。归档接口按消息批量查询，
 * 每次临时签发短时 URL，避免把 Base64 正文塞进历史消息响应或 MySQL 大字段。
 */
@Service
public class ChatAttachmentArchiveService {

    private static final Logger log = LoggerFactory.getLogger(ChatAttachmentArchiveService.class);
    private static final String STATUS_READY = "READY";
    private static final String STATUS_UNAVAILABLE = "UNAVAILABLE";

    private final JdbcTemplate jdbc;
    private final ObjectProvider<ChatAttachmentObjectStore> objectStoreProvider;
    private final ChatAttachmentProperties properties;
    private final AtomicBoolean schemaReady = new AtomicBoolean(false);

    public ChatAttachmentArchiveService(
            JdbcTemplate jdbc,
            ObjectProvider<ChatAttachmentObjectStore> objectStoreProvider,
            ChatAttachmentProperties properties) {
        this.jdbc = jdbc;
        this.objectStoreProvider = objectStoreProvider;
        this.properties = properties;
    }

    /** 把一条已归档用户消息中的 IMAGE/DOCUMENT 片段写入对象存储和附件元数据表。 */
    public void archiveUserParts(
            String archiveMessageId,
            String ownerId,
            String sessionId,
            List<ChatContentPart> parts) {
        if (archiveMessageId == null || archiveMessageId.isBlank() || parts == null || parts.isEmpty()) {
            return;
        }
        ensureSchema();
        Set<String> existing = new LinkedHashSet<>(jdbc.query(
                "SELECT attachment_id FROM md_chat_archive_attachment WHERE message_id = ?",
                (rs, rowNum) -> rs.getString(1),
                archiveMessageId));
        ChatAttachmentObjectStore store = objectStoreProvider.getIfAvailable();
        for (int index = 0; index < parts.size(); index++) {
            ChatContentPart part = parts.get(index);
            if (part == null) {
                continue;
            }
            String type = upper(part.type());
            if (!"IMAGE".equals(type) && !"DOCUMENT".equals(type)) {
                continue;
            }
            String attachmentId = safeAttachmentId(part.id(), archiveMessageId, index);
            if (existing.contains(attachmentId)) {
                continue;
            }
            byte[] content;
            try {
                content = decode(part.data());
            } catch (IllegalArgumentException error) {
                log.warn("[ChatAttachment] 跳过非法 Base64 附件 message={} index={}", archiveMessageId, index);
                continue;
            }
            if (content.length == 0) {
                continue;
            }
            String mimeType = normalizedMime(ChatContentAssembler.resolveMimeType(part));
            String fileName = safeFileName(part.name(), type, mimeType);
            String sha256 = sha256(content);
            String archiveAttachmentId = sha256(archiveMessageId + "\u0000" + attachmentId);
            String objectKey = objectKey(ownerId, archiveMessageId, archiveAttachmentId);
            String status = STATUS_UNAVAILABLE;
            if (store != null) {
                try {
                    store.put(objectKey, content, mimeType, sha256, fileName);
                    status = STATUS_READY;
                } catch (RuntimeException error) {
                    log.warn("[ChatAttachment] 上传附件失败 message={} name={} err={}",
                            archiveMessageId, fileName, error.getMessage());
                }
            }
            try {
                jdbc.update("""
                                INSERT IGNORE INTO md_chat_archive_attachment
                                  (archive_attachment_id, message_id, attachment_id, attachment_type,
                                   file_name, mime_type, size_bytes, sha256, storage_bucket,
                                   storage_key, status, created_at_ms)
                                VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
                                """,
                        archiveAttachmentId, archiveMessageId, attachmentId, type,
                        fileName, mimeType, content.length, sha256,
                        status.equals(STATUS_READY) && store != null ? store.bucket() : "",
                        status.equals(STATUS_READY) ? objectKey : "",
                        status, System.currentTimeMillis());
            } catch (RuntimeException error) {
                if (store != null && status.equals(STATUS_READY)) {
                    store.delete(objectKey);
                }
                throw error;
            }
        }
    }

    /** 按归档消息批量返回附件；返回顺序与附件上传顺序一致。 */
    public Map<String, List<AgentStateViews.Message.Attachment>> byMessageIds(
            Collection<String> messageIds) {
        if (messageIds == null || messageIds.isEmpty()) {
            return Map.of();
        }
        ensureSchema();
        List<String> ids = messageIds.stream()
                .filter(id -> id != null && !id.isBlank())
                .distinct()
                .toList();
        if (ids.isEmpty()) {
            return Map.of();
        }
        ChatAttachmentObjectStore store = objectStoreProvider.getIfAvailable();
        long now = System.currentTimeMillis();
        long ttlSeconds = Math.max(60L, properties.getPresignTtl().toSeconds());
        Long expiresAtMs = now + ttlSeconds * 1000L;
        Map<String, List<AgentStateViews.Message.Attachment>> result = new LinkedHashMap<>();
        int chunk = 100;
        for (int from = 0; from < ids.size(); from += chunk) {
            List<String> slice = ids.subList(from, Math.min(ids.size(), from + chunk));
            String placeholders = String.join(",", Collections.nCopies(slice.size(), "?"));
            jdbc.query(
                    "SELECT message_id, attachment_id, attachment_type, file_name, mime_type,"
                            + " size_bytes, storage_key, status"
                            + " FROM md_chat_archive_attachment"
                            + " WHERE message_id IN (" + placeholders + ")"
                            + " ORDER BY message_id, created_at_ms, archive_attachment_id",
                    rs -> {
                        String messageId = rs.getString("message_id");
                        String status = rs.getString("status");
                        String key = rs.getString("storage_key");
                        String url = null;
                        boolean available = STATUS_READY.equals(status) && store != null
                                && key != null && !key.isBlank();
                        if (available) {
                            try {
                                url = store.presignedDownloadUrl(key, ttlSeconds);
                                available = url != null && !url.isBlank();
                            } catch (RuntimeException error) {
                                available = false;
                                log.warn("[ChatAttachment] 生成附件链接失败 message={} err={}",
                                        messageId, error.getMessage());
                            }
                        }
                        result.computeIfAbsent(messageId, ignored -> new ArrayList<>())
                                .add(new AgentStateViews.Message.Attachment(
                                        rs.getString("attachment_id"),
                                        rs.getString("attachment_type"),
                                        rs.getString("file_name"),
                                        rs.getString("mime_type"),
                                        rs.getLong("size_bytes"),
                                        url,
                                        available ? expiresAtMs : null,
                                        available));
                    },
                    slice.toArray());
        }
        result.replaceAll((ignored, rows) -> List.copyOf(rows));
        return result;
    }

    /** 会话硬删除：先删对象，再删元数据；对象删除失败只告警，不阻断会话主记录删除。 */
    public int deleteSession(String ownerId, String sessionId) {
        ensureSchema();
        String owner = ownerId == null ? "" : ownerId.trim();
        List<String> keys = jdbc.query(
                "SELECT a.storage_key FROM md_chat_archive_attachment a"
                        + " JOIN md_chat_archive_message m ON m.message_id = a.message_id"
                        + " WHERE m.owner_id = ? AND m.session_id = ?"
                        + " AND a.storage_key IS NOT NULL AND a.storage_key <> ''",
                (rs, rowNum) -> rs.getString(1),
                owner, sessionId);
        ChatAttachmentObjectStore store = objectStoreProvider.getIfAvailable();
        if (store != null) {
            for (String key : keys) {
                try {
                    store.delete(key);
                } catch (RuntimeException error) {
                    log.warn("[ChatAttachment] 删除会话附件对象失败 key={} err={}",
                            key, error.getMessage());
                }
            }
        }
        return jdbc.update(
                "DELETE a FROM md_chat_archive_attachment a"
                        + " JOIN md_chat_archive_message m ON m.message_id = a.message_id"
                        + " WHERE m.owner_id = ? AND m.session_id = ?",
                owner, sessionId);
    }

    private void ensureSchema() {
        if (schemaReady.get()) {
            return;
        }
        synchronized (schemaReady) {
            if (schemaReady.get()) {
                return;
            }
            jdbc.execute("""
                    CREATE TABLE IF NOT EXISTS md_chat_archive_attachment (
                      archive_attachment_id VARCHAR(64) PRIMARY KEY,
                      message_id VARCHAR(96) NOT NULL,
                      attachment_id VARCHAR(128) NOT NULL,
                      attachment_type VARCHAR(16) NOT NULL,
                      file_name VARCHAR(255) NOT NULL,
                      mime_type VARCHAR(128) NOT NULL,
                      size_bytes BIGINT NOT NULL,
                      sha256 CHAR(64) NOT NULL,
                      storage_bucket VARCHAR(128) NOT NULL,
                      storage_key VARCHAR(512) NOT NULL,
                      status VARCHAR(16) NOT NULL,
                      created_at_ms BIGINT NOT NULL,
                      UNIQUE (message_id, attachment_id)
                    )
                    """);
            schemaReady.set(true);
        }
    }

    private String objectKey(String ownerId, String messageId, String archiveAttachmentId) {
        String prefix = properties.getPrefix() == null ? "" : properties.getPrefix().trim();
        while (prefix.startsWith("/")) {
            prefix = prefix.substring(1);
        }
        if (!prefix.isEmpty() && !prefix.endsWith("/")) {
            prefix += "/";
        }
        String owner = sha256((ownerId == null ? "" : ownerId).getBytes(StandardCharsets.UTF_8))
                .substring(0, 16);
        return prefix + owner + "/" + messageId + "/" + archiveAttachmentId;
    }

    private static byte[] decode(String raw) {
        if (raw == null || raw.isBlank()) {
            throw new IllegalArgumentException("附件数据为空");
        }
        int comma = raw.indexOf(',');
        String encoded = raw.startsWith("data:") && comma >= 0 ? raw.substring(comma + 1) : raw;
        return Base64.getDecoder().decode(encoded);
    }

    private static String safeAttachmentId(String raw, String messageId, int index) {
        if (raw != null && raw.matches("[A-Za-z0-9_-]{1,128}")) {
            return raw;
        }
        return "att-" + sha256(messageId + ":" + index).substring(0, 24);
    }

    private static String safeFileName(String raw, String type, String mimeType) {
        String name = raw == null ? "" : raw.replace('\\', '/');
        int slash = name.lastIndexOf('/');
        if (slash >= 0) {
            name = name.substring(slash + 1);
        }
        name = name.replaceAll("[\\p{Cntrl}]", "").trim();
        if (name.isEmpty()) {
            name = "IMAGE".equals(type) ? "image" : "document";
        }
        return name.length() <= 255 ? name : name.substring(name.length() - 255);
    }

    private static String normalizedMime(String raw) {
        String value = raw == null ? "" : raw.trim().toLowerCase(Locale.ROOT);
        if (value.length() > 128) {
            value = value.substring(0, 128);
        }
        return value.isBlank() ? "application/octet-stream" : value;
    }

    private static String upper(String raw) {
        return raw == null ? "" : raw.trim().toUpperCase(Locale.ROOT);
    }

    private static String sha256(byte[] input) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(input));
        } catch (Exception error) {
            throw new IllegalStateException("Cannot hash chat attachment", error);
        }
    }

    private static String sha256(String input) {
        return sha256(input.getBytes(StandardCharsets.UTF_8));
    }
}

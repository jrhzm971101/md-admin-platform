package com.md.agentplatform.server.artifact;

import org.springframework.dao.DuplicateKeyException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Transactional;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Artifact 元数据、配额和 Turn 消息绑定。
 *
 * <p>文件正文不在本类里。这里的每一条 READY 记录都是下载接口的授权事实，
 * 对象存储里即使存在同名对象，没有 READY 元数据也不能下载。
 */
@Repository
public class ArtifactRepository {

    private static final String COLUMNS =
            "artifact_id, turn_id, run_id, root_agent_name, producer_agent_name,"
                    + " owner_id, session_id, file_name, mime_type, size_bytes, sha256,"
                    + " storage_bucket, storage_key, object_version_id, status, operation_key,"
                    + " created_at_ms, ready_at_ms, expires_at_ms, deleted_at_ms";

    private final JdbcTemplate jdbc;

    public ArtifactRepository(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    @Transactional
    public ArtifactRecord reserve(ReservationRequest request) {
        ensureQuotaRow(request.ownerId());
        Long used = jdbc.queryForObject(
                "SELECT reserved_bytes FROM md_chat_artifact_quota"
                        + " WHERE owner_id = ? FOR UPDATE",
                Long.class,
                request.ownerId());
        long occupied = used == null ? 0L : used;

        ArtifactRecord existing = findByOperationKey(request.operationKey());
        if (existing != null) {
            if (ArtifactService.STATUS_READY.equals(existing.status())
                    || ArtifactService.STATUS_UPLOADING.equals(existing.status())) {
                return existing;
            }
            if (ArtifactService.STATUS_FAILED.equals(existing.status())) {
                if (occupied + request.sizeBytes() > request.maxBytesPerOwner()) {
                    throw new ArtifactException(ArtifactException.Kind.QUOTA,
                            "当前用户的文件存储额度已满");
                }
                int changed = jdbc.update(
                        "UPDATE md_chat_artifact SET status = ?, object_version_id = NULL,"
                                + " failure_code = NULL, created_at_ms = ?, ready_at_ms = NULL,"
                                + " expires_at_ms = NULL, deleted_at_ms = NULL"
                                + " WHERE artifact_id = ? AND status = ?",
                        ArtifactService.STATUS_UPLOADING,
                        request.createdAtMs(),
                        existing.artifactId(),
                        ArtifactService.STATUS_FAILED);
                if (changed == 1) {
                    addQuota(request.ownerId(), request.sizeBytes());
                    return require(request.artifactId());
                }
            }
            throw new ArtifactException(ArtifactException.Kind.INVALID,
                    "这次文件操作已经完成或失效，请重新生成");
        }

        if (request.sizeBytes() <= 0) {
            throw new ArtifactException(ArtifactException.Kind.INVALID, "不能导出空文件");
        }
        if (request.sizeBytes() > request.maxFileBytes()) {
            throw new ArtifactException(ArtifactException.Kind.QUOTA,
                    "文件超过单文件大小上限");
        }
        if (occupied + request.sizeBytes() > request.maxBytesPerOwner()) {
            throw new ArtifactException(ArtifactException.Kind.QUOTA,
                    "当前用户的文件存储额度已满");
        }
        if (count(
                "SELECT COUNT(*) FROM md_chat_artifact"
                        + " WHERE turn_id = ? AND status IN (?, ?)",
                request.turnId(),
                ArtifactService.STATUS_UPLOADING,
                ArtifactService.STATUS_READY) >= request.maxFilesPerTurn()) {
            throw new ArtifactException(ArtifactException.Kind.QUOTA,
                    "本轮对话生成的文件数量已达上限");
        }
        if (count(
                "SELECT COUNT(*) FROM md_chat_artifact"
                        + " WHERE root_agent_name = ? AND owner_id = ? AND session_id = ?"
                        + " AND status IN (?, ?)",
                request.rootAgentName(),
                request.ownerId(),
                request.sessionId(),
                ArtifactService.STATUS_UPLOADING,
                ArtifactService.STATUS_READY) >= request.maxFilesPerSession()) {
            throw new ArtifactException(ArtifactException.Kind.QUOTA,
                    "当前会话的文件数量已达上限");
        }

        jdbc.update(
                "INSERT INTO md_chat_artifact ("
                        + COLUMNS + ") VALUES (?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?)",
                request.artifactId(),
                request.turnId(),
                request.runId(),
                request.rootAgentName(),
                request.producerAgentName(),
                request.ownerId(),
                request.sessionId(),
                request.fileName(),
                request.mimeType(),
                request.sizeBytes(),
                request.sha256(),
                request.storageBucket(),
                request.storageKey(),
                null,
                ArtifactService.STATUS_UPLOADING,
                request.operationKey(),
                request.createdAtMs(),
                null,
                null,
                null);
        addQuota(request.ownerId(), request.sizeBytes());
        return require(request.artifactId());
    }

    @Transactional
    public ArtifactRecord markReady(String artifactId, String versionId, long readyAtMs,
                                    long expiresAtMs) {
        int changed = jdbc.update(
                "UPDATE md_chat_artifact SET status = ?, object_version_id = ?,"
                        + " ready_at_ms = ?, expires_at_ms = ?, failure_code = NULL"
                        + " WHERE artifact_id = ? AND status = ?",
                ArtifactService.STATUS_READY,
                versionId,
                readyAtMs,
                expiresAtMs,
                artifactId,
                ArtifactService.STATUS_UPLOADING);
        if (changed != 1) {
            ArtifactRecord current = findByArtifactId(artifactId);
            if (current != null && ArtifactService.STATUS_READY.equals(current.status())) {
                return current;
            }
            throw new ArtifactException(ArtifactException.Kind.UNAVAILABLE,
                    "文件登记状态已变化，请重新生成");
        }
        return require(artifactId);
    }

    @Transactional
    public void markFailed(String artifactId, String failureCode) {
        ArtifactRecord current = findByArtifactId(artifactId);
        if (current == null || !ArtifactService.STATUS_UPLOADING.equals(current.status())) {
            return;
        }
        int changed = jdbc.update(
                "UPDATE md_chat_artifact SET status = ?, failure_code = ?"
                        + " WHERE artifact_id = ? AND status = ?",
                ArtifactService.STATUS_FAILED,
                failureCode,
                artifactId,
                ArtifactService.STATUS_UPLOADING);
        if (changed == 1) {
            releaseQuota(current.ownerId(), current.sizeBytes());
        }
    }

    public ArtifactRecord findByArtifactId(String artifactId) {
        List<ArtifactRecord> rows = jdbc.query(
                "SELECT " + COLUMNS + " FROM md_chat_artifact WHERE artifact_id = ?",
                this::map,
                artifactId);
        return rows.isEmpty() ? null : rows.get(0);
    }

    public ArtifactRecord findByOperationKey(String operationKey) {
        List<ArtifactRecord> rows = jdbc.query(
                "SELECT " + COLUMNS + " FROM md_chat_artifact WHERE operation_key = ?",
                this::map,
                operationKey);
        return rows.isEmpty() ? null : rows.get(0);
    }

    public List<ArtifactRecord> findReadyByRun(String runId) {
        return jdbc.query(
                "SELECT " + COLUMNS + " FROM md_chat_artifact"
                        + " WHERE run_id = ? AND status = ? AND ready_at_ms IS NOT NULL"
                        + " ORDER BY ready_at_ms, artifact_id",
                this::map,
                runId,
                ArtifactService.STATUS_READY);
    }

    public List<ArtifactRecord> listSession(String agentName, String ownerId, String sessionId) {
        return jdbc.query(
                "SELECT " + COLUMNS + " FROM md_chat_artifact"
                        + " WHERE root_agent_name = ? AND owner_id = ? AND session_id = ?"
                        + " AND status IN (?, ?, ?, ?)"
                        + " ORDER BY created_at_ms, artifact_id",
                this::map,
                agentName,
                ownerId,
                sessionId,
                ArtifactService.STATUS_READY,
                ArtifactService.STATUS_EXPIRED,
                ArtifactService.STATUS_DELETING,
                ArtifactService.STATUS_DELETED);
    }

    /** 会话删除不依赖当前 agent 名：同一会话可能由多个 agent 产出文件。 */
    public List<ArtifactRecord> listSessionForOwner(String ownerId, String sessionId) {
        return jdbc.query(
                "SELECT " + COLUMNS + " FROM md_chat_artifact"
                        + " WHERE owner_id = ? AND session_id = ? AND status <> ?"
                        + " ORDER BY created_at_ms, artifact_id",
                this::map,
                ownerId == null ? "" : ownerId,
                sessionId,
                ArtifactService.STATUS_DELETED);
    }

    /** 给后台清理任务取一小批到期、失败残留或上次删除中断的记录。 */
    public List<ArtifactRecord> findCleanupCandidates(long nowMs, long staleBeforeMs, int limit) {
        int bounded = Math.max(1, Math.min(limit, 500));
        return jdbc.query(
                "SELECT " + COLUMNS + " FROM md_chat_artifact"
                        + " WHERE (status = ? AND expires_at_ms IS NOT NULL AND expires_at_ms <= ?)"
                        + " OR (status IN (?, ?) AND created_at_ms <= ?)"
                        + " OR status IN (?, ?)"
                        + " ORDER BY created_at_ms LIMIT " + bounded,
                this::map,
                ArtifactService.STATUS_READY,
                nowMs,
                ArtifactService.STATUS_UPLOADING,
                ArtifactService.STATUS_FAILED,
                staleBeforeMs,
                ArtifactService.STATUS_EXPIRED,
                ArtifactService.STATUS_DELETING);
    }

    /**
     * 以条件状态切 DELETING 并释放额度。对象删除在事务外执行；
     * 进程中途退出时记录仍是 DELETING，下一次任务会继续删同一个对象。
     */
    @Transactional
    public ArtifactRecord claimDeletion(String artifactId, long nowMs) {
        List<ArtifactRecord> rows = jdbc.query(
                "SELECT " + COLUMNS + " FROM md_chat_artifact"
                        + " WHERE artifact_id = ? FOR UPDATE",
                this::map,
                artifactId);
        if (rows.isEmpty()) {
            return null;
        }
        ArtifactRecord artifact = rows.get(0);
        if (ArtifactService.STATUS_DELETED.equals(artifact.status())) {
            return null;
        }
        if (ArtifactService.STATUS_DELETING.equals(artifact.status())) {
            return artifact;
        }
        boolean heldQuota = ArtifactService.STATUS_READY.equals(artifact.status())
                || ArtifactService.STATUS_UPLOADING.equals(artifact.status());
        jdbc.update(
                "UPDATE md_chat_artifact SET status = ?, deleted_at_ms = ?"
                        + " WHERE artifact_id = ? AND status = ?",
                ArtifactService.STATUS_DELETING,
                nowMs,
                artifactId,
                artifact.status());
        if (heldQuota) {
            releaseQuota(artifact.ownerId(), artifact.sizeBytes());
        }
        return require(artifactId);
    }

    public void markDeleted(String artifactId, long deletedAtMs) {
        jdbc.update(
                "UPDATE md_chat_artifact SET status = ?, deleted_at_ms = ?"
                        + " WHERE artifact_id = ? AND status = ?",
                ArtifactService.STATUS_DELETED,
                deletedAtMs,
                artifactId,
                ArtifactService.STATUS_DELETING);
    }

    public void bindMessage(String turnId, String runId, String messageId, String role) {
        if (blank(turnId) || blank(messageId)) {
            return;
        }
        try {
            jdbc.update(
                    "INSERT INTO md_chat_turn_message"
                            + " (turn_id, message_id, run_id, message_role, created_at_ms)"
                            + " VALUES (?, ?, ?, ?, ?)",
                    turnId,
                    messageId,
                    runId,
                    role,
                    System.currentTimeMillis());
        } catch (DuplicateKeyException ignored) {
            // 消息已经绑定到首次记录的 Turn。确认恢复重复到达同一消息时保持原关联。
        }
    }

    public Map<String, String> findTurnIds(List<String> messageIds) {
        if (messageIds == null || messageIds.isEmpty()) {
            return Map.of();
        }
        List<String> unique = messageIds.stream()
                .filter(id -> !blank(id))
                .distinct()
                .limit(500)
                .toList();
        if (unique.isEmpty()) {
            return Map.of();
        }
        String placeholders = String.join(",", java.util.Collections.nCopies(unique.size(), "?"));
        Map<String, String> result = new LinkedHashMap<>();
        jdbc.query(
                "SELECT message_id, turn_id FROM md_chat_turn_message"
                        + " WHERE message_id IN (" + placeholders + ")",
                rs -> {
                    result.put(rs.getString("message_id"), rs.getString("turn_id"));
                },
                unique.toArray());
        return result;
    }

    private void ensureQuotaRow(String ownerId) {
        try {
            jdbc.update(
                    "INSERT INTO md_chat_artifact_quota (owner_id, reserved_bytes, updated_at_ms)"
                            + " VALUES (?, 0, ?)",
                    ownerId,
                    System.currentTimeMillis());
        } catch (DuplicateKeyException ignored) {
            // 正常路径：行已经存在，下面的 SELECT ... FOR UPDATE 负责跨实例串行化。
        }
    }

    private void addQuota(String ownerId, long bytes) {
        jdbc.update(
                "UPDATE md_chat_artifact_quota SET reserved_bytes = reserved_bytes + ?,"
                        + " updated_at_ms = ? WHERE owner_id = ?",
                bytes,
                System.currentTimeMillis(),
                ownerId);
    }

    private void releaseQuota(String ownerId, long bytes) {
        jdbc.update(
                "UPDATE md_chat_artifact_quota"
                        + " SET reserved_bytes = CASE WHEN reserved_bytes > ?"
                        + " THEN reserved_bytes - ? ELSE 0 END, updated_at_ms = ?"
                        + " WHERE owner_id = ?",
                bytes,
                bytes,
                System.currentTimeMillis(),
                ownerId);
    }

    private int count(String sql, Object... args) {
        Integer value = jdbc.queryForObject(sql, Integer.class, args);
        return value == null ? 0 : value;
    }

    private ArtifactRecord require(String artifactId) {
        ArtifactRecord artifact = findByArtifactId(artifactId);
        if (artifact == null) {
            throw new ArtifactException(ArtifactException.Kind.UNAVAILABLE,
                    "文件登记记录不存在");
        }
        return artifact;
    }

    private ArtifactRecord map(ResultSet rs, int rowNum) throws SQLException {
        return new ArtifactRecord(
                rs.getString("artifact_id"),
                rs.getString("turn_id"),
                rs.getString("run_id"),
                rs.getString("root_agent_name"),
                rs.getString("producer_agent_name"),
                rs.getString("owner_id"),
                rs.getString("session_id"),
                rs.getString("file_name"),
                rs.getString("mime_type"),
                rs.getLong("size_bytes"),
                rs.getString("sha256"),
                rs.getString("storage_bucket"),
                rs.getString("storage_key"),
                rs.getString("object_version_id"),
                rs.getString("status"),
                rs.getString("operation_key"),
                rs.getLong("created_at_ms"),
                nullableLong(rs, "ready_at_ms"),
                nullableLong(rs, "expires_at_ms"),
                nullableLong(rs, "deleted_at_ms"));
    }

    private static Long nullableLong(ResultSet rs, String column) throws SQLException {
        long value = rs.getLong(column);
        return rs.wasNull() ? null : value;
    }

    private static boolean blank(String value) {
        return value == null || value.isBlank();
    }

    public record ReservationRequest(
            String artifactId,
            String turnId,
            String runId,
            String rootAgentName,
            String producerAgentName,
            String ownerId,
            String sessionId,
            String fileName,
            String mimeType,
            long sizeBytes,
            String sha256,
            String storageBucket,
            String storageKey,
            String operationKey,
            long createdAtMs,
            long maxFileBytes,
            int maxFilesPerTurn,
            int maxFilesPerSession,
            long maxBytesPerOwner) {
    }
}

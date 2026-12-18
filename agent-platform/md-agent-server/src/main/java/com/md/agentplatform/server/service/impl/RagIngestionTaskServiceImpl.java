package com.md.agentplatform.server.service.impl;

import com.md.agentplatform.model.common.response.PageResult;
import com.md.agentplatform.model.rag.RagIngestionResult;
import com.md.agentplatform.model.rag.RagIngestionTaskStatus;
import com.md.agentplatform.model.rag.response.RagIngestionTaskView;
import com.md.agentplatform.server.config.RagMultimodalProperties;
import com.md.agentplatform.server.config.RagProperties;
import com.md.agentplatform.server.rag.RagIngestionProgress;
import com.md.agentplatform.server.rag.RagResourceStorage;
import com.md.agentplatform.server.rag.RagTextUtils;
import com.md.agentplatform.server.service.RagIngestionService;
import com.md.agentplatform.server.service.RagIngestionTaskService;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.concurrent.ThreadPoolTaskExecutor;
import org.springframework.stereotype.Service;
import org.springframework.web.server.ResponseStatusException;

import javax.sql.DataSource;
import java.net.InetAddress;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.EnumMap;
import java.util.EnumSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * 文档异步入库状态机。
 *
 * <p>上传请求只负责把文件放进暂存存储并写入 QUEUED 任务；真正的解析、VLM 和向量化
 * 在独立线程池执行。每个阶段通过 CAS 更新数据库，页面轮询即可看到进度。workerId
 * 用于防止同一任务被多个服务实例重复消费。
 */
@Service
public class RagIngestionTaskServiceImpl implements RagIngestionTaskService {

    private static final Logger log = LoggerFactory.getLogger(RagIngestionTaskServiceImpl.class);

    private static final Map<RagIngestionTaskStatus, Set<RagIngestionTaskStatus>> TRANSITIONS =
            new EnumMap<>(RagIngestionTaskStatus.class);

    static {
        TRANSITIONS.put(RagIngestionTaskStatus.QUEUED, EnumSet.of(
                RagIngestionTaskStatus.PARSING, RagIngestionTaskStatus.FAILED));
        TRANSITIONS.put(RagIngestionTaskStatus.PARSING, EnumSet.of(
                RagIngestionTaskStatus.ANALYZING_MEDIA,
                RagIngestionTaskStatus.EMBEDDING,
                RagIngestionTaskStatus.FAILED));
        TRANSITIONS.put(RagIngestionTaskStatus.ANALYZING_MEDIA, EnumSet.of(
                RagIngestionTaskStatus.ANALYZING_MEDIA,
                RagIngestionTaskStatus.EMBEDDING,
                RagIngestionTaskStatus.FAILED));
        TRANSITIONS.put(RagIngestionTaskStatus.EMBEDDING, EnumSet.of(
                RagIngestionTaskStatus.INDEXING, RagIngestionTaskStatus.FAILED));
        TRANSITIONS.put(RagIngestionTaskStatus.INDEXING, EnumSet.of(
                RagIngestionTaskStatus.SUCCEEDED, RagIngestionTaskStatus.FAILED));
        TRANSITIONS.put(RagIngestionTaskStatus.SUCCEEDED, EnumSet.noneOf(RagIngestionTaskStatus.class));
        TRANSITIONS.put(RagIngestionTaskStatus.FAILED, EnumSet.noneOf(RagIngestionTaskStatus.class));
    }

    private final JdbcTemplate jdbc;
    private final AtomicBoolean schemaReady = new AtomicBoolean(false);
    private final ObjectProvider<RagResourceStorage> storageProvider;
    private final RagProperties ragProperties;
    private final RagMultimodalProperties multimodalProperties;
    private final RagIngestionService ingestionService;
    private final ThreadPoolTaskExecutor executor;
    private final String workerId;

    public RagIngestionTaskServiceImpl(
            DataSource dataSource,
            ObjectProvider<RagResourceStorage> storageProvider,
            RagProperties ragProperties,
            RagMultimodalProperties multimodalProperties,
            RagIngestionService ingestionService,
            @Qualifier("ragIngestionExecutor") ThreadPoolTaskExecutor executor) {
        this.jdbc = new JdbcTemplate(dataSource);
        this.storageProvider = storageProvider;
        this.ragProperties = ragProperties;
        this.multimodalProperties = multimodalProperties;
        this.ingestionService = ingestionService;
        this.executor = executor;
        this.workerId = workerName();
    }

    @Override
    public RagIngestionTaskView enqueueUpload(
            Path uploadedFile, String fileName, String userId, String ownerName) {
        ensureSchema();
        requireIdentity(userId);
        String taskId = newTaskId();
        String safeName = safeFileName(fileName);
        String originalLocation = "upload://" + safeName;
        String parentDocId = parentId(userId, originalLocation);
        String sourceKind;
        String sourceRef;
        String mediaType;
        validateUpload(uploadedFile);
        try {
            RagResourceStorage storage = storageProvider.getIfAvailable();
            mediaType = probeMediaType(uploadedFile, safeName);
            String stagingName = stagingFileName(safeName);
            if (storage != null) {
                String prefix = trimSlash(multimodalProperties.getTosPrefix());
                String key = prefix + "/ingestion-staging/" + taskId + "/" + stagingName;
                storage.put(uploadedFile, key, mediaType, fileName);
                sourceKind = "TOS";
                sourceRef = key;
            } else {
                Path target = localStagingFile(taskId, safeName);
                Files.createDirectories(target.getParent());
                Files.copy(uploadedFile, target, StandardCopyOption.REPLACE_EXISTING);
                sourceKind = "LOCAL";
                sourceRef = target.toString();
            }
        } catch (Exception e) {
            throw new ResponseStatusException(
                    HttpStatus.SERVICE_UNAVAILABLE,
                    "文档暂存失败，请稍后重试: " + safeMessage(e),
                    e);
        }

        long now = System.currentTimeMillis();
        jdbc.update("""
                        INSERT INTO md_rag_ingestion_task(
                            task_id, parent_doc_id, source_name, source_kind, source_ref,
                            original_location, media_type, owner_user_id, owner_name,
                            status, message, created_at_ms, updated_at_ms
                        ) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
                        """,
                taskId, parentDocId, safeName, sourceKind, sourceRef,
                originalLocation, mediaType,
                userId, ownerName, RagIngestionTaskStatus.QUEUED.name(),
                "已收到文档，等待后台处理", now, now);
        submit(taskId);
        return getById(taskId);
    }

    @Override
    public RagIngestionTaskView enqueueLocation(
            String location, String userId, String ownerName) {
        ensureSchema();
        requireIdentity(userId);
        if (location == null || location.isBlank()) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "文档地址不能为空");
        }
        String normalized = location.trim();
        String taskId = newTaskId();
        String sourceName = RagTextUtils.fileName(normalized);
        long now = System.currentTimeMillis();
        jdbc.update("""
                        INSERT INTO md_rag_ingestion_task(
                            task_id, parent_doc_id, source_name, source_kind, source_ref,
                            original_location, media_type, owner_user_id, owner_name,
                            status, message, created_at_ms, updated_at_ms
                        ) VALUES (?, ?, ?, 'LOCATION', ?, ?, ?, ?, ?, ?, ?, ?, ?)
                        """,
                taskId, parentId(userId, normalized), sourceName, normalized, normalized,
                null, userId, ownerName, RagIngestionTaskStatus.QUEUED.name(),
                "已提交，等待后台处理", now, now);
        submit(taskId);
        return getById(taskId);
    }

    @Override
    public PageResult<RagIngestionTaskView> list(
            String userId, boolean includeAll, int page, int size) {
        ensureSchema();
        requireIdentity(userId);
        int safePage = Math.max(1, page);
        int safeSize = Math.max(1, Math.min(size, 100));
        String where = includeAll ? "" : " WHERE owner_user_id = ?";
        Object[] countArgs = includeAll ? new Object[0] : new Object[]{userId};
        Long total = jdbc.queryForObject(
                "SELECT COUNT(*) FROM md_rag_ingestion_task" + where,
                Long.class,
                countArgs);
        Object[] rowsArgs;
        if (includeAll) {
            rowsArgs = new Object[]{safeSize, (safePage - 1) * safeSize};
        } else {
            rowsArgs = new Object[]{userId, safeSize, (safePage - 1) * safeSize};
        }
        List<RagIngestionTaskView> items = jdbc.query(
                "SELECT * FROM md_rag_ingestion_task" + where
                        + " ORDER BY created_at_ms DESC LIMIT ? OFFSET ?",
                this::mapRow,
                rowsArgs);
        return PageResult.of(items, total == null ? 0 : total, safePage, safeSize);
    }

    @Override
    public RagIngestionTaskView get(String taskId, String userId, boolean includeAll) {
        ensureSchema();
        requireIdentity(userId);
        RagIngestionTaskView view = getById(taskId);
        if (!includeAll && !userId.equals(view.ownerUserId())) {
            throw new ResponseStatusException(HttpStatus.FORBIDDEN, "不能查看其他用户的入库任务");
        }
        return view;
    }

    private void submit(String taskId) {
        try {
            executor.execute(() -> run(taskId));
        } catch (RuntimeException e) {
            jdbc.update("""
                            UPDATE md_rag_ingestion_task
                            SET status = ?, message = ?, error_message = ?,
                                updated_at_ms = ?, finished_at_ms = ?
                            WHERE task_id = ? AND status = ?
                            """,
                    RagIngestionTaskStatus.FAILED.name(),
                    "后台任务队列已满，请稍后重试",
                    safeMessage(e),
                    System.currentTimeMillis(),
                    System.currentTimeMillis(),
                    taskId,
                    RagIngestionTaskStatus.QUEUED.name());
        }
    }

    private void run(String taskId) {
        if (!claim(taskId)) {
            return;
        }
        Path downloaded = null;
        try {
            advance(taskId, RagIngestionTaskStatus.PARSING, "正在读取并解析文档内容");
            TaskRow row = row(taskId);
            RagIngestionProgress progress =
                    (status, message) -> advance(taskId, status, message);
            RagIngestionResult result;
            if ("LOCATION".equals(row.sourceKind())) {
                result = ingestionService.ingestLocation(
                        row.sourceRef(), row.ownerUserId(), row.ownerName(), progress);
            } else {
                Path source;
                if ("TOS".equals(row.sourceKind())) {
                    downloaded = localStagingFile(taskId, row.sourceName());
                    storage().download(row.sourceRef(), downloaded);
                    source = downloaded;
                } else {
                    source = Path.of(row.sourceRef());
                }
                result = ingestionService.ingestPath(
                        source, row.sourceName(), row.ownerUserId(), row.ownerName(), progress);
            }
            if (result != null && result.success()) {
                complete(taskId, result);
            } else {
                fail(taskId, result == null ? "文档入库未返回结果" : result.message());
            }
        } catch (Exception e) {
            log.error("[RAG Task] 入库任务失败 task={}", taskId, e);
            fail(taskId, safeMessage(e));
        } finally {
            cleanup(row(taskId), downloaded);
        }
    }

    private boolean claim(String taskId) {
        long now = System.currentTimeMillis();
        return jdbc.update("""
                        UPDATE md_rag_ingestion_task
                        SET worker_id = ?, started_at_ms = ?, updated_at_ms = ?,
                            message = '后台任务已接单，准备解析'
                        WHERE task_id = ? AND status = ?
                        """,
                workerId, now, now, taskId, RagIngestionTaskStatus.QUEUED.name()) == 1;
    }

    private void advance(
            String taskId, RagIngestionTaskStatus target, String message) {
        TaskRow row = row(taskId);
        RagIngestionTaskStatus current = row.status();
        if (current.terminal()) {
            return;
        }
        if (current != target && !TRANSITIONS.get(current).contains(target)) {
            throw new IllegalStateException(
                    "非法入库状态迁移: " + current + " -> " + target);
        }
        long now = System.currentTimeMillis();
        int updated = jdbc.update("""
                        UPDATE md_rag_ingestion_task
                        SET status = ?, message = ?, updated_at_ms = ?
                        WHERE task_id = ? AND worker_id = ? AND status = ?
                        """,
                target.name(), message, now, taskId, workerId, current.name());
        if (updated != 1) {
            throw new IllegalStateException("入库任务状态已变化，停止旧 worker 更新");
        }
    }

    private void complete(String taskId, RagIngestionResult result) {
        long now = System.currentTimeMillis();
        int updated = jdbc.update("""
                        UPDATE md_rag_ingestion_task
                        SET status = ?, message = ?, document_id = ?, chunks_indexed = ?,
                            error_message = NULL, updated_at_ms = ?, finished_at_ms = ?
                        WHERE task_id = ? AND worker_id = ? AND status = ?
                        """,
                RagIngestionTaskStatus.SUCCEEDED.name(),
                "文档已入库，可在列表中检索",
                result.documentId(),
                Math.max(0, result.chunksIndexed()),
                now,
                now,
                taskId,
                workerId,
                RagIngestionTaskStatus.INDEXING.name());
        if (updated != 1) {
            throw new IllegalStateException("入库完成状态写入失败");
        }
    }

    private void fail(String taskId, String error) {
        long now = System.currentTimeMillis();
        jdbc.update("""
                        UPDATE md_rag_ingestion_task
                        SET status = ?, message = ?, error_message = ?,
                            updated_at_ms = ?, finished_at_ms = ?
                        WHERE task_id = ? AND worker_id = ?
                          AND status NOT IN (?, ?)
                        """,
                RagIngestionTaskStatus.FAILED.name(),
                "文档处理失败",
                clip(error, 2_000),
                now,
                now,
                taskId,
                workerId,
                RagIngestionTaskStatus.SUCCEEDED.name(),
                RagIngestionTaskStatus.FAILED.name());
    }

    private void cleanup(TaskRow row, Path downloaded) {
        try {
            if (downloaded != null) {
                Files.deleteIfExists(downloaded);
            }
            if ("TOS".equals(row.sourceKind())) {
                storage().delete(row.sourceRef());
            } else if ("LOCAL".equals(row.sourceKind())) {
                Path staged = Path.of(row.sourceRef());
                Files.deleteIfExists(staged);
                if (staged.getParent() != null) {
                    Files.deleteIfExists(staged.getParent());
                }
            }
        } catch (Exception e) {
            log.warn("[RAG Task] 清理暂存文件失败 task={}: {}", row.taskId(), e.getMessage());
        }
    }

    private RagIngestionTaskView getById(String taskId) {
        List<RagIngestionTaskView> rows = jdbc.query(
                "SELECT * FROM md_rag_ingestion_task WHERE task_id = ?",
                this::mapRow,
                taskId);
        if (rows.isEmpty()) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND, "入库任务不存在");
        }
        return rows.getFirst();
    }

    private TaskRow row(String taskId) {
        List<TaskRow> rows = jdbc.query(
                "SELECT * FROM md_rag_ingestion_task WHERE task_id = ?",
                this::mapRowForWorker,
                taskId);
        if (rows.isEmpty()) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND, "入库任务不存在");
        }
        return rows.getFirst();
    }

    private RagIngestionTaskView mapRow(ResultSet rs, int ignored) throws SQLException {
        return new RagIngestionTaskView(
                rs.getString("task_id"),
                rs.getString("document_id"),
                rs.getString("parent_doc_id"),
                rs.getString("source_name"),
                rs.getString("owner_user_id"),
                rs.getString("owner_name"),
                RagIngestionTaskStatus.valueOf(rs.getString("status")),
                rs.getString("message"),
                rs.getInt("chunks_indexed"),
                rs.getString("error_message"),
                rs.getLong("created_at_ms"),
                nullableLong(rs, "started_at_ms"),
                rs.getLong("updated_at_ms"),
                nullableLong(rs, "finished_at_ms"));
    }

    private TaskRow mapRowForWorker(ResultSet rs, int ignored) throws SQLException {
        return new TaskRow(
                rs.getString("task_id"),
                rs.getString("source_name"),
                rs.getString("source_kind"),
                rs.getString("source_ref"),
                rs.getString("owner_user_id"),
                rs.getString("owner_name"),
                RagIngestionTaskStatus.valueOf(rs.getString("status")));
    }

    private Path localStagingFile(String taskId, String fileName) {
        return Path.of(ragProperties.getIngestionStagingDir())
                .toAbsolutePath()
                .normalize()
                .resolve(taskId)
                .resolve(stagingFileName(fileName));
    }

    private RagResourceStorage storage() {
        RagResourceStorage storage = storageProvider.getIfAvailable();
        if (storage == null) {
            throw new IllegalStateException("当前环境缺少 TOS 存储，无法读取上传暂存文件");
        }
        return storage;
    }

    private String parentId(String userId, String location) {
        return RagTextUtils.stableDocumentId(
                "upload", userId, RagTextUtils.sourceKey(location));
    }

    private void validateUpload(Path uploadedFile) {
        if (uploadedFile == null || !Files.isRegularFile(uploadedFile)) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "上传文件不存在");
        }
        try {
            long size = Files.size(uploadedFile);
            if (size <= 0) {
                throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "上传文件不能为空");
            }
            if (size > ragProperties.getMaxFileBytes()) {
                throw new ResponseStatusException(
                        HttpStatus.PAYLOAD_TOO_LARGE,
                        "上传文件超过大小上限: " + ragProperties.getMaxFileBytes() + "B");
            }
        } catch (ResponseStatusException e) {
            throw e;
        } catch (Exception e) {
            throw new ResponseStatusException(
                    HttpStatus.SERVICE_UNAVAILABLE,
                    "读取上传文件失败: " + safeMessage(e),
                    e);
        }
    }

    private void ensureSchema() {
        if (schemaReady.get()) {
            return;
        }
        synchronized (schemaReady) {
            if (!schemaReady.get()) {
                jdbc.execute("""
                        CREATE TABLE IF NOT EXISTS md_rag_ingestion_task (
                            task_id VARCHAR(64) NOT NULL PRIMARY KEY,
                            document_id VARCHAR(128) DEFAULT NULL,
                            parent_doc_id VARCHAR(128) NOT NULL,
                            source_name VARCHAR(512) NOT NULL,
                            source_kind VARCHAR(16) NOT NULL,
                            source_ref VARCHAR(2048) NOT NULL,
                            original_location VARCHAR(2048) NOT NULL,
                            media_type VARCHAR(128) DEFAULT NULL,
                            owner_user_id VARCHAR(128) NOT NULL,
                            owner_name VARCHAR(255) DEFAULT NULL,
                            status VARCHAR(32) NOT NULL,
                            message VARCHAR(1024) DEFAULT NULL,
                            chunks_indexed INT NOT NULL DEFAULT 0,
                            error_message VARCHAR(2048) DEFAULT NULL,
                            worker_id VARCHAR(128) DEFAULT NULL,
                            created_at_ms BIGINT NOT NULL,
                            started_at_ms BIGINT DEFAULT NULL,
                            updated_at_ms BIGINT NOT NULL,
                            finished_at_ms BIGINT DEFAULT NULL
                        )
                        """);
                schemaReady.set(true);
            }
        }
    }

    private static String newTaskId() {
        return "rag-" + UUID.randomUUID().toString().replace("-", "");
    }

    private static String workerName() {
        String host;
        try {
            host = InetAddress.getLocalHost().getHostName();
        } catch (Exception e) {
            host = "unknown";
        }
        return host + "-" + ProcessHandle.current().pid() + "-"
                + UUID.randomUUID().toString().substring(0, 8);
    }

    private static String safeFileName(String fileName) {
        String name = fileName == null || fileName.isBlank()
                ? "document.txt"
                : RagTextUtils.fileName(fileName);
        String safe = name.replaceAll("[\\\\/:*?\"<>|\\p{Cntrl}]", "_");
        if (safe.isBlank() || ".".equals(safe) || "..".equals(safe)) {
            return "document.txt";
        }
        return safe.length() <= 180 ? safe : safe.substring(safe.length() - 180);
    }

    /**
     * 本地暂存和对象存储的内部路径只使用 ASCII 文件名，避免容器 POSIX locale
     * 无法编码中文路径；原始文件名仍保存在任务展示字段和文档标题中。
     */
    private static String stagingFileName(String fileName) {
        String extension = RagTextUtils.extension(fileName).replaceAll("[^a-z0-9]", "");
        if (extension.isBlank()) {
            extension = "bin";
        } else if (extension.length() > 16) {
            extension = extension.substring(0, 16);
        }
        return "source." + extension;
    }

    private static String probeMediaType(Path path, String fileName) {
        try {
            String detected = Files.probeContentType(path);
            if (detected != null && !detected.isBlank()) {
                return detected;
            }
        } catch (Exception ignored) {
            // 推断失败不影响入库，XML/文本等格式由扩展名继续判断。
        }
        return switch (RagTextUtils.extension(fileName)) {
            case "pdf" -> "application/pdf";
            case "png" -> "image/png";
            case "jpg", "jpeg" -> "image/jpeg";
            case "mp4" -> "video/mp4";
            case "md" -> "text/markdown";
            default -> "application/octet-stream";
        };
    }

    private static Long nullableLong(ResultSet rs, String column) throws SQLException {
        long value = rs.getLong(column);
        return rs.wasNull() ? null : value;
    }

    private static void requireIdentity(String userId) {
        if (userId == null || userId.isBlank()) {
            throw new ResponseStatusException(HttpStatus.UNAUTHORIZED, "缺少可信用户身份");
        }
    }

    private static String trimSlash(String value) {
        String text = value == null || value.isBlank()
                ? "md-agent-platform/rag-resources"
                : value.trim();
        while (text.endsWith("/")) {
            text = text.substring(0, text.length() - 1);
        }
        return text;
    }

    private static String safeMessage(Throwable error) {
        String message = error == null ? null : error.getMessage();
        return message == null || message.isBlank()
                ? error == null ? "未知错误" : error.getClass().getSimpleName()
                : message;
    }

    private static String clip(String value, int max) {
        if (value == null) {
            return null;
        }
        return value.length() <= max ? value : value.substring(0, max);
    }

    private record TaskRow(
            String taskId,
            String sourceName,
            String sourceKind,
            String sourceRef,
            String ownerUserId,
            String ownerName,
            RagIngestionTaskStatus status) {
    }
}

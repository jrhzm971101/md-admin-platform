package com.md.agentplatform.server.artifact;

import com.md.agentplatform.model.chat.response.ChatArtifactView;
import com.md.agentplatform.server.config.ArtifactProperties;
import com.md.agentplatform.server.config.SandboxProperties;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.web.util.UriUtils;

import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.text.Normalizer;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.HexFormat;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;

/**
 * 文件生成、保存、登记和下载授权的唯一业务入口。
 *
 * <p>调用顺序是“先预留元数据和配额，再上传，最后切 READY”。下载只认 READY，
 * 因而 TOS 上的半成品或数据库登记失败后留下的孤儿对象永远不会被当成成功文件。
 */
public class ArtifactService {

    public static final String STATUS_UPLOADING = "UPLOADING";
    public static final String STATUS_READY = "READY";
    public static final String STATUS_FAILED = "FAILED";
    public static final String STATUS_EXPIRED = "EXPIRED";
    public static final String STATUS_DELETING = "DELETING";
    public static final String STATUS_DELETED = "DELETED";

    private static final Logger log = LoggerFactory.getLogger(ArtifactService.class);
    private static final DateTimeFormatter ID_DATE =
            DateTimeFormatter.ofPattern("yyyyMMdd").withZone(ZoneId.of("Asia/Shanghai"));

    private final ArtifactRepository repository;
    private final ArtifactObjectStore objects;
    private final ArtifactProperties properties;
    private final SandboxProperties sandboxProperties;

    ArtifactService(
            ArtifactRepository repository,
            ArtifactObjectStore objects,
            ArtifactProperties properties,
            SandboxProperties sandboxProperties) {
        this.repository = repository;
        this.objects = objects;
        this.properties = properties;
        this.sandboxProperties = sandboxProperties;
    }

    /**
     * 保存平台直接生成的文本类文件。格式与 MIME 由工具决定，模型只提供内容和名称。
     */
    public ChatArtifactView createExport(
            ArtifactToolContext context,
            String toolName,
            String requestedFileName,
            String extension,
            String mimeType,
            byte[] content) {
        requireContext(context);
        if (content == null) {
            throw new ArtifactException(ArtifactException.Kind.INVALID, "文件内容不能为空");
        }
        String fileName = safeFileName(requestedFileName, extension);
        return store(context, toolName, fileName, mimeType, content);
    }

    /**
     * 保存从沙箱/工作区读取的任意文件，保留原扩展名并按扩展名推导 MIME 类型。
     */
    public ChatArtifactView createUploadedFile(
            ArtifactToolContext context,
            String toolName,
            String requestedFileName,
            byte[] content) {
        requireContext(context);
        if (content == null || content.length == 0) {
            throw new ArtifactException(ArtifactException.Kind.INVALID, "文件内容不能为空");
        }
        String fileName = safeFileNamePreservingExtension(requestedFileName);
        String mimeType = mimeTypeForFileName(fileName);
        return store(context, toolName, fileName, mimeType, content);
    }

    /**
     * 会话硬删除时清理该会话的全部产物：TOS 对象删除成功后才切 DELETED，
     * 失败保留 DELETING 交给后台清理任务继续，不留下不可追踪的半删状态。
     */
    public int deleteSessionArtifacts(String ownerId, String sessionId) {
        List<ArtifactRecord> rows = repository.listSessionForOwner(
                ownerId == null ? "" : ownerId, sessionId);
        int deleted = 0;
        for (ArtifactRecord row : rows) {
            ArtifactRecord claimed = repository.claimDeletion(
                    row.artifactId(), System.currentTimeMillis());
            if (claimed == null) {
                continue;
            }
            try {
                objects.delete(claimed.storageKey());
                repository.markDeleted(claimed.artifactId(), System.currentTimeMillis());
                deleted++;
            } catch (RuntimeException error) {
                log.warn("[Artifact] 会话删除产物失败 artifact={} err={}",
                        claimed.artifactId(), error.getMessage());
            }
        }
        return deleted;
    }

    private ChatArtifactView store(
            ArtifactToolContext context,
            String toolName,
            String fileName,
            String mimeType,
            byte[] content) {
        String sha256 = sha256(content);
        String operationKey = sha256(String.join("\u0000",
                context.rootAgentName(),
                context.ownerId(),
                context.sessionId(),
                context.turnId(),
                context.runId(),
                toolName,
                fileName,
                sha256));
        String artifactId = "art-" + ID_DATE.format(java.time.Instant.now())
                + "-" + UUID.randomUUID().toString().replace("-", "").substring(0, 16);
        String bucket = sandboxProperties.getSnapshot().getTos().getBucket();
        String storageKey = objectPrefix() + artifactId + "/content";
        long now = System.currentTimeMillis();

        ArtifactRepository.ReservationRequest request =
                new ArtifactRepository.ReservationRequest(
                        artifactId,
                        context.turnId(),
                        context.runId(),
                        context.rootAgentName(),
                        context.producerAgentName(),
                        context.ownerId(),
                        context.sessionId(),
                        fileName,
                        mimeType,
                        content.length,
                        sha256,
                        bucket,
                        storageKey,
                        operationKey,
                        now,
                        properties.getMaxFileBytes(),
                        properties.getMaxFilesPerTurn(),
                        properties.getMaxFilesPerSession(),
                        properties.getMaxBytesPerOwner());
        ArtifactRecord artifact = repository.reserve(request);
        if (artifact.ready()) {
            return view(artifact);
        }

        boolean uploaded = false;
        try {
            ArtifactObjectStore.StoredObject stored =
                    objects.put(artifact.storageKey(), content, artifact.mimeType(),
                            artifact.sha256(), artifact.fileName());
            uploaded = true;
            long readyAt = System.currentTimeMillis();
            ArtifactRecord ready = repository.markReady(
                    artifact.artifactId(),
                    stored.versionId(),
                    readyAt,
                    readyAt + properties.getRetention().toMillis());
            log.info("[Artifact] ready artifact={} turn={} run={} agent={} bytes={}",
                    ready.artifactId(), ready.turnId(), ready.runId(), ready.rootAgentName(),
                    ready.sizeBytes());
            return view(ready);
        } catch (RuntimeException error) {
            if (uploaded) {
                try {
                    objects.delete(artifact.storageKey());
                } catch (RuntimeException cleanupError) {
                    log.warn("[Artifact] 上传后登记失败，对象补偿删除未完成 artifact={} err={}",
                            artifact.artifactId(), cleanupError.getClass().getSimpleName());
                }
            }
            String code = error instanceof ArtifactException artifactError
                    ? artifactError.kind().name() : "UPLOAD_FAILED";
            try {
                repository.markFailed(artifact.artifactId(), code);
            } catch (RuntimeException markerError) {
                log.warn("[Artifact] 标记失败状态也失败 artifact={} err={}",
                        artifact.artifactId(), markerError.getClass().getSimpleName());
            }
            if (error instanceof ArtifactException artifactError) {
                throw artifactError;
            }
            throw new ArtifactException(ArtifactException.Kind.UNAVAILABLE,
                    "文件保存失败，请稍后重试", error);
        }
    }

    public List<ChatArtifactView> listSession(String agentName, String ownerId, String sessionId) {
        if (blank(agentName) || blank(ownerId) || blank(sessionId)) {
            return List.of();
        }
        return repository.listSession(agentName.trim(), ownerId.trim(), sessionId.trim()).stream()
                .map(this::view)
                .toList();
    }

    /** 给 ChatStreamService 在工具结束和流收口时补发当前 run 已提交的文件。 */
    public List<ChatArtifactView> readyByRun(String runId) {
        if (blank(runId)) {
            return List.of();
        }
        return repository.findReadyByRun(runId.trim()).stream()
                .map(this::view)
                .filter(item -> STATUS_READY.equals(item.status()))
                .toList();
    }

    /** 下载前统一重新鉴权；跨主体访问故意返回 NOT_FOUND，不泄露 Artifact 是否存在。 */
    public Download openDownload(String agentName, String actor, String artifactId) {
        ArtifactRecord artifact = repository.findByArtifactId(trim(artifactId));
        if (artifact == null
                || !artifact.rootAgentName().equals(trim(agentName))
                || !artifact.ownerId().equals(trim(actor))) {
            throw new ArtifactException(ArtifactException.Kind.NOT_FOUND, "文件不存在");
        }
        long now = System.currentTimeMillis();
        if (STATUS_EXPIRED.equals(artifact.status())
                || STATUS_DELETING.equals(artifact.status())
                || STATUS_DELETED.equals(artifact.status())
                || artifact.expiresAtMs() != null && artifact.expiresAtMs() <= now) {
            throw new ArtifactException(ArtifactException.Kind.GONE, "文件已过期或被删除");
        }
        if (!STATUS_READY.equals(artifact.status())) {
            throw new ArtifactException(ArtifactException.Kind.NOT_FOUND, "文件不存在");
        }
        InputStream content = objects.open(artifact.storageKey());
        return new Download(
                artifact.fileName(),
                artifact.mimeType(),
                artifact.sizeBytes(),
                content);
    }

    /** Turn 绑定是对话恢复能力的一部分，失败不能把正常回答打断。 */
    public void bindMessage(String turnId, String runId, String messageId, String role) {
        try {
            repository.bindMessage(turnId, runId, messageId, role);
        } catch (RuntimeException error) {
            log.warn("[Artifact] 绑定 Turn 消息失败 turn={} message={} role={} err={}",
                    turnId, messageId, role, error.getClass().getSimpleName());
        }
    }

    public Map<String, String> turnIdsByMessageIds(List<String> messageIds) {
        try {
            return repository.findTurnIds(messageIds);
        } catch (RuntimeException error) {
            log.warn("[Artifact] 读取 Turn 消息绑定失败 err={}", error.getClass().getSimpleName());
            return Map.of();
        }
    }

    private ChatArtifactView view(ArtifactRecord artifact) {
        long now = System.currentTimeMillis();
        String status = artifact.status();
        if (STATUS_READY.equals(status)
                && artifact.expiresAtMs() != null
                && artifact.expiresAtMs() <= now) {
            status = STATUS_EXPIRED;
        } else if (STATUS_DELETING.equals(status)) {
            status = STATUS_DELETED;
        }
        String downloadUrl = STATUS_READY.equals(status) ? downloadUrl(artifact, now) : null;
        return new ChatArtifactView(
                artifact.artifactId(),
                artifact.turnId(),
                artifact.fileName(),
                artifact.mimeType(),
                artifact.sizeBytes(),
                artifact.sha256(),
                status,
                downloadUrl,
                artifact.expiresAtMs());
    }

    private String downloadUrl(ArtifactRecord artifact, long now) {
        long ttlSeconds = properties.getPresignTtl() == null
                ? 7L * 24 * 3600
                : properties.getPresignTtl().toSeconds();
        if (artifact.expiresAtMs() != null) {
            long remaining = (artifact.expiresAtMs() - now) / 1000;
            if (remaining > 0) {
                ttlSeconds = Math.min(ttlSeconds, remaining);
            }
        }
        try {
            String direct = objects.presignedDownloadUrl(artifact.storageKey(), ttlSeconds);
            if (!blank(direct)) {
                return direct;
            }
        } catch (RuntimeException error) {
            // 直链生成失败时回落平台代理，不因为预签名服务短暂异常让文件卡片消失。
            log.warn("[Artifact] 生成直链失败，回落平台下载代理 artifact={} err={}",
                    artifact.artifactId(), error.getMessage());
        }
        return "/api/agents/" + UriUtils.encodePathSegment(artifact.rootAgentName(), StandardCharsets.UTF_8)
                + "/chat/artifacts/"
                + UriUtils.encodePathSegment(artifact.artifactId(), StandardCharsets.UTF_8)
                + "/download";
    }

    private String objectPrefix() {
        String prefix = trim(properties.getPrefix()).replaceAll("^/+|/+$", "");
        return prefix.isEmpty() ? "" : prefix + "/";
    }

    private static void requireContext(ArtifactToolContext context) {
        if (context == null || !context.complete()) {
            throw new ArtifactException(ArtifactException.Kind.INVALID,
                    "当前对话缺少可信的用户或会话上下文，不能生成文件");
        }
    }

    static String safeFileName(String requested, String extension) {
        String ext = trim(extension).toLowerCase(Locale.ROOT);
        if (!ext.startsWith(".")) {
            ext = "." + ext;
        }
        String name = sanitizeFileName(requested);
        int dot = name.lastIndexOf('.');
        if (dot > 0 && name.substring(dot).matches("\\.[A-Za-z0-9]{1,12}")) {
            name = name.substring(0, dot);
        }
        if (name.isEmpty() || name.matches("[._ -]+")) {
            name = "download";
        }
        int maxBase = Math.max(1, 120 - ext.length());
        if (name.length() > maxBase) {
            name = name.substring(0, maxBase).replaceAll("[. ]+$", "");
        }
        return name + ext;
    }

    static String safeFileNamePreservingExtension(String requested) {
        String name = sanitizeFileName(requested);
        if (name.isEmpty() || name.matches("[._ -]+")) {
            return "download";
        }
        int dot = name.lastIndexOf('.');
        if (dot > 0 && name.substring(dot).matches("\\.[A-Za-z0-9]{1,12}")) {
            String ext = name.substring(dot).toLowerCase(Locale.ROOT);
            String base = name.substring(0, dot).replaceAll("[. ]+$", "");
            if (base.isEmpty()) {
                base = "download";
            }
            int maxBase = Math.max(1, 120 - ext.length());
            if (base.length() > maxBase) {
                base = base.substring(0, maxBase).replaceAll("[. ]+$", "");
            }
            return (base.isEmpty() ? "download" : base) + ext;
        }
        return name.length() > 120 ? name.substring(0, 120).replaceAll("[. ]+$", "") : name;
    }

    private static String sanitizeFileName(String requested) {
        String name = Normalizer.normalize(requested == null ? "" : requested, Normalizer.Form.NFC);
        int slash = Math.max(name.lastIndexOf('/'), name.lastIndexOf('\\'));
        if (slash >= 0) {
            name = name.substring(slash + 1);
        }
        name = name.replace('\\', '_').replace('/', '_');
        name = name.replaceAll("[\\p{Cntrl}<>:\"|?*]", "_");
        name = name.replaceAll("\\s+", " ").trim();
        name = name.replaceAll("[. ]+$", "");
        name = name.replaceAll("^\\.+", "").trim();
        if (name.isEmpty() || name.equals(".") || name.equals("..")) {
            name = "download";
        }
        return name;
    }

    static String mimeTypeForFileName(String fileName) {
        String lower = fileName == null ? "" : fileName.toLowerCase(Locale.ROOT);
        int dot = lower.lastIndexOf('.');
        String ext = dot >= 0 ? lower.substring(dot) : "";
        return switch (ext) {
            case ".txt", ".log", ".conf", ".ini", ".properties", ".sql" -> "text/plain; charset=utf-8";
            case ".md", ".markdown" -> "text/markdown; charset=utf-8";
            case ".csv", ".tsv" -> "text/csv; charset=utf-8";
            case ".json" -> "application/json; charset=utf-8";
            case ".xml", ".yaml", ".yml" -> "text/plain; charset=utf-8";
            case ".html", ".htm" -> "text/html; charset=utf-8";
            case ".xlsx" -> "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet";
            case ".xls" -> "application/vnd.ms-excel";
            case ".docx" -> "application/vnd.openxmlformats-officedocument.wordprocessingml.document";
            case ".doc" -> "application/msword";
            case ".pptx" -> "application/vnd.openxmlformats-officedocument.presentationml.presentation";
            case ".pdf" -> "application/pdf";
            case ".zip" -> "application/zip";
            case ".gz", ".tgz" -> "application/gzip";
            case ".png" -> "image/png";
            case ".jpg", ".jpeg" -> "image/jpeg";
            case ".gif" -> "image/gif";
            case ".svg" -> "image/svg+xml";
            default -> "application/octet-stream";
        };
    }

    private static String sha256(byte[] content) {
        return sha256Bytes(content);
    }

    private static String sha256(String value) {
        return sha256Bytes(value.getBytes(StandardCharsets.UTF_8));
    }

    private static String sha256Bytes(byte[] value) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(value));
        } catch (Exception e) {
            throw new IllegalStateException("SHA-256 unavailable", e);
        }
    }

    private static String trim(String value) {
        return value == null ? "" : value.trim();
    }

    private static boolean blank(String value) {
        return value == null || value.isBlank();
    }

    public record Download(
            String fileName,
            String mimeType,
            long sizeBytes,
            InputStream content) {
    }
}

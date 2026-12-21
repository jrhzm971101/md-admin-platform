package com.md.agentplatform.server.service.impl;

import com.md.agentplatform.model.rag.RagDocument;
import com.md.agentplatform.model.rag.RagIngestionResult;
import com.md.agentplatform.model.rag.RagIngestionTaskStatus;
import com.md.agentplatform.server.config.RagProperties;
import com.md.agentplatform.server.rag.RagChunk;
import com.md.agentplatform.server.rag.RagIndexRequest;
import com.md.agentplatform.server.rag.RagIndexer;
import com.md.agentplatform.server.rag.RagIngestionProgress;
import com.md.agentplatform.server.rag.RagMultimodalDocumentProcessor;
import com.md.agentplatform.server.common.UserFacingErrors;
import com.md.agentplatform.server.rag.RagTextUtils;
import com.md.agentplatform.server.service.RagIngestionService;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.util.FileCopyUtils;

import java.io.FileOutputStream;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URI;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.UUID;

/**
 * 上传文档入库：解析正文与图片/视频资源 → TOS → OCR/视觉文本 → chunk → ES。
 */
@Service
public class RagIngestionServiceImpl implements RagIngestionService {

    private static final Logger log = LoggerFactory.getLogger(RagIngestionServiceImpl.class);

    private final RagIndexer indexer;
    private final RagProperties properties;
    private final RagMultimodalDocumentProcessor multimodalProcessor;

    public RagIngestionServiceImpl(
            RagIndexer indexer,
            RagProperties properties,
            RagMultimodalDocumentProcessor multimodalProcessor) {
        this.indexer = indexer;
        this.properties = properties;
        this.multimodalProcessor = multimodalProcessor;
    }

    @Override
    public RagIngestionResult ingestLocation(
            String location,
            String userId,
            String ownerName,
            RagIngestionProgress progress) {
        if (isBlank(userId)) {
            return failure("缺少当前用户身份，不能写入知识库");
        }
        if (isBlank(location)) {
            return failure("文件路径或 URL 不能为空");
        }

        Path temp = null;
        try {
            String fileName = RagTextUtils.fileName(location);
            Path sourcePath;
            if (location.startsWith("http://") || location.startsWith("https://")) {
                temp = download(location, fileName);
                sourcePath = temp;
            } else {
                sourcePath = Path.of(location).toAbsolutePath().normalize();
            }
            if (!Files.isRegularFile(sourcePath)) {
                return failure("文件不存在或无法访问，请确认路径后重试");
            }
            long size = Files.size(sourcePath);
            if (size <= 0 || size > properties.getMaxFileBytes()) {
                return failure("文件大小不合法，允许范围 1B-" + properties.getMaxFileBytes() + "B");
            }
            return ingestFile(sourcePath, fileName, location, userId, ownerName, progress);
        } catch (Exception e) {
            log.warn("[RAG] 文档入库失败 location={} user={}: {}", location, userId, e.getMessage(), e);
            return failure(UserFacingErrors.forDocumentIngestion(e));
        } finally {
            deleteTemp(temp);
        }
    }

    @Override
    public RagIngestionResult ingestPath(
            Path path,
            String fileName,
            String userId,
            String ownerName,
            RagIngestionProgress progress) {
        if (isBlank(userId)) {
            return failure("缺少当前用户身份，不能写入知识库");
        }
        if (path == null || !Files.isRegularFile(path)) {
            return failure("上传文件不存在");
        }
        try {
            long size = Files.size(path);
            if (size <= 0 || size > properties.getMaxFileBytes()) {
                return failure("文件大小不合法，允许范围 1B-" + properties.getMaxFileBytes() + "B");
            }
        } catch (Exception e) {
            return failure("读取上传文件大小失败: " + e.getMessage());
        }
        String safeName = isBlank(fileName)
                ? "upload.txt"
                : RagTextUtils.fileName(fileName);
        return ingestFile(
                path, safeName, "upload://" + safeName, userId, ownerName, progress);
    }

    private RagIngestionResult ingestFile(
            Path path,
            String fileName,
            String sourceLocation,
            String userId,
            String ownerName,
            RagIngestionProgress progress) {
        try {
            progress.stage(RagIngestionTaskStatus.PARSING, "正在解析文档正文、图片和视频");
            String sourceName = fileName;
            String parentId = RagTextUtils.stableDocumentId(
                    "upload", userId, RagTextUtils.sourceKey(sourceLocation));
            List<RagChunk> chunks = multimodalProcessor.process(
                    path, sourceName, parentId, progress);
            if (chunks.isEmpty()) {
                return failure("文档解析后没有可入库内容");
            }

            String runId = "upload-" + UUID.randomUUID();
            RagIndexRequest request = RagIndexRequest.builder()
                    .parentDocId(parentId)
                    .titleBase(sourceName)
                    .sourceName(sourceName)
                    .sourceUrl(sourceLocation)
                    .channel("upload")
                    .docType("upload")
                    .mediaType(mediaType(fileName))
                    .ownerUserId(userId)
                    .ownerName(isBlank(ownerName) ? userId : ownerName)
                    .visibility(RagDocument.VISIBILITY_PUBLIC)
                    .allowedUserKeys(List.of())
                    .allowedGroupNames(List.of())
                    .syncRunId(runId)
                    .chunks(chunks)
                    .build();
            return indexer.index(request, progress);
        } catch (Exception e) {
            log.warn("[RAG] 解析文档失败 fileName={}: {}", fileName, e.getMessage(), e);
            return failure(UserFacingErrors.forDocumentIngestion(e));
        } catch (OutOfMemoryError e) {
            log.error("[RAG] 解析文档内存不足 fileName={}", fileName, e);
            return failure(UserFacingErrors.forDocumentIngestion(e));
        }
    }

    private Path download(String location, String fileName) throws Exception {
        HttpURLConnection connection = (HttpURLConnection) URI.create(location)
                .toURL().openConnection();
        connection.setInstanceFollowRedirects(true);
        connection.setConnectTimeout(properties.getConnectTimeoutMs());
        connection.setReadTimeout(properties.getReadTimeoutMs());
        long contentLength = connection.getContentLengthLong();
        if (contentLength > properties.getMaxFileBytes()) {
            throw new IllegalArgumentException("远程文件超过大小限制");
        }
        Path temp = Files.createTempFile(
                "rag-download-", "." + RagTextUtils.extension(fileName));
        try (InputStream input = connection.getInputStream();
             FileOutputStream output = new FileOutputStream(temp.toFile())) {
            FileCopyUtils.copy(input, output);
        }
        return temp;
    }

    private static String mediaType(String fileName) {
        String extension = RagTextUtils.extension(fileName);
        return switch (extension) {
            case "pdf" -> "application/pdf";
            case "doc" -> "application/msword";
            case "docx" -> "application/vnd.openxmlformats-officedocument.wordprocessingml.document";
            case "md" -> "text/markdown";
            case "csv" -> "text/csv";
            case "json" -> "application/json";
            case "html", "htm" -> "text/html";
            case "png" -> "image/png";
            case "jpg", "jpeg" -> "image/jpeg";
            case "webp" -> "image/webp";
            case "gif" -> "image/gif";
            case "bmp" -> "image/bmp";
            case "mp4" -> "video/mp4";
            case "mov" -> "video/quicktime";
            case "webm" -> "video/webm";
            case "avi" -> "video/x-msvideo";
            case "mkv" -> "video/x-matroska";
            default -> "text/plain";
        };
    }

    private static RagIngestionResult failure(String message) {
        return new RagIngestionResult(false, null, null, 0, message);
    }

    private static boolean isBlank(String value) {
        return value == null || value.isBlank();
    }

    private static void deleteTemp(Path path) {
        if (path == null) {
            return;
        }
        try {
            Files.deleteIfExists(path);
        } catch (Exception e) {
            log.debug("[RAG] 临时文件删除失败 path={}", path, e);
        }
    }
}

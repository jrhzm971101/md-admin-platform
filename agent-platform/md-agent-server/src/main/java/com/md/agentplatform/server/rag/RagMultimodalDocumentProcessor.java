package com.md.agentplatform.server.rag;

import com.md.agentplatform.model.rag.RagResource;
import com.md.agentplatform.model.rag.RagIngestionTaskStatus;
import com.md.agentplatform.server.config.RagMultimodalProperties;
import com.md.agentplatform.server.config.RagProperties;
import io.agentscope.core.rag.reader.ReaderInput;
import io.agentscope.core.rag.reader.TextReader;
import io.agentscope.core.rag.reader.WordReader;
import org.apache.pdfbox.Loader;
import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.pdfbox.pdmodel.PDPage;
import org.apache.pdfbox.pdmodel.PDResources;
import org.apache.pdfbox.pdmodel.graphics.PDXObject;
import org.apache.pdfbox.pdmodel.graphics.image.PDImageXObject;
import org.apache.pdfbox.rendering.PDFRenderer;
import org.apache.pdfbox.text.PDFTextStripper;
import org.apache.poi.xwpf.usermodel.XWPFDocument;
import org.apache.poi.xwpf.usermodel.XWPFPictureData;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.stereotype.Component;

import javax.imageio.ImageIO;
import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 多模态文档解析主流程。
 *
 * <p>处理顺序固定为：
 * <ol>
 *   <li>按文件类型提取正文和内嵌资源；</li>
 *   <li>原资源上传 TOS，保存稳定的 {@code tos://bucket/key}；</li>
 *   <li>通过短期签名地址调用视觉模型生成描述和 OCR；</li>
 *   <li>把资源说明写回正文并切片，随后统一交给 {@link RagIndexer} 做 BM25/向量入库。</li>
 * </ol>
 *
 * <p>这里不直接写 ES。这样文本、图片、视频都复用同一套清洗、去重、向量化和旧版本清理逻辑，
 * 不会出现“文本一份规则、图片另一份规则”的双轨实现。
 */
@Component
public class RagMultimodalDocumentProcessor {

    private static final Pattern RESOURCE_MARKER =
            Pattern.compile("\\[\\[RAG_RESOURCE:([A-Za-z0-9_-]+)]]");

    private final RagProperties ragProperties;
    private final RagMultimodalProperties properties;
    private final ObjectProvider<RagResourceStorage> storageProvider;
    private final RagVisualAnalyzer visualAnalyzer;
    private final RagVideoAnalyzer videoAnalyzer;

    public RagMultimodalDocumentProcessor(
            RagProperties ragProperties,
            RagMultimodalProperties properties,
            ObjectProvider<RagResourceStorage> storageProvider,
            RagVisualAnalyzer visualAnalyzer,
            RagVideoAnalyzer videoAnalyzer) {
        this.ragProperties = ragProperties;
        this.properties = properties;
        this.storageProvider = storageProvider;
        this.visualAnalyzer = visualAnalyzer;
        this.videoAnalyzer = videoAnalyzer;
    }

    public List<RagChunk> process(Path source, String fileName, String parentDocId) {
        return process(source, fileName, parentDocId, RagIngestionProgress.NOOP);
    }

    public List<RagChunk> process(
            Path source,
            String fileName,
            String parentDocId,
            RagIngestionProgress progress) {
        String extension = RagTextUtils.extension(fileName);
        try {
            return switch (extension) {
                case "png", "jpg", "jpeg", "webp", "bmp", "gif" ->
                        processStandaloneImage(source, fileName, parentDocId, progress);
                case "mp4", "mov", "m4v", "webm", "avi", "mkv" ->
                        processVideo(source, fileName, parentDocId, progress);
                case "pdf" -> processPdf(source, fileName, parentDocId, progress);
                case "doc", "docx" -> processWord(source, fileName, parentDocId, progress);
                default -> processPlainText(source, fileName, parentDocId, progress);
            };
        } catch (Exception e) {
            if (e instanceof IllegalStateException state) {
                throw state;
            }
            throw new IllegalStateException("多模态文档解析失败: " + e.getMessage(), e);
        }
    }

    private List<RagChunk> processPlainText(
            Path source,
            String fileName,
            String parentDocId,
            RagIngestionProgress progress) throws Exception {
        var documents = new TextReader().read(ReaderInput.fromFile(source.toFile())).block();
        StringBuilder text = new StringBuilder();
        if (documents != null) {
            for (var document : documents) {
                String value = document.getMetadata().getContentText();
                if (value != null && !value.isBlank()) {
                    if (!text.isEmpty()) {
                        text.append("\n\n");
                    }
                    text.append(value);
                }
            }
        }
        return toChunks(text.toString(), List.of());
    }

    private List<RagChunk> processStandaloneImage(
            Path source,
            String fileName,
            String parentDocId,
            RagIngestionProgress progress) throws Exception {
        ResourceContext context = ResourceContext.create(
                properties, storageProvider, visualAnalyzer, progress, parentDocId);
        RagResource resource = context.image(
                Files.readAllBytes(source), mimeType(fileName), fileName, null, "独立图片 " + fileName);
        return toChunks(resourceBlock(resource), List.of(resource));
    }

    private List<RagChunk> processVideo(
            Path source,
            String fileName,
            String parentDocId,
            RagIngestionProgress progress) throws Exception {
        RagResourceStorage store = requireStorage();
        String hash = sha256(source);
        String key = objectKey(parentDocId, "videos", hash, RagTextUtils.extension(fileName));
        RagResourceStorage.StoredResource stored =
                store.put(source, key, mimeType(fileName), fileName);
        RagVideoAnalyzer.RagVideoAnalysis analysis;
        try {
            long ttl = Math.max(
                    properties.getPreviewTtlSeconds(),
                    properties.getVisionTimeoutMs() / 1_000L + 300L);
            String signed = store.presignedUrl(stored.key(), ttl);
            progress.stage(RagIngestionTaskStatus.ANALYZING_MEDIA, "正在调用视觉模型理解视频");
            analysis = videoAnalyzer.analyzeVideo(
                    signed,
                    "企业知识库视频 " + fileName + "，请按时间顺序解析画面、字幕和可见文字。");
        } catch (RuntimeException error) {
            try {
                store.delete(stored.key());
            } catch (RuntimeException ignored) {
                // 保留原始视觉理解错误，避免清理异常遮蔽真正失败原因。
            }
            throw error;
        }

        StringBuilder visualDescription = new StringBuilder();
        if (analysis.caption() != null && !analysis.caption().isBlank()) {
            visualDescription.append(analysis.caption().trim());
        }
        if (analysis.timeline() != null && !analysis.timeline().isBlank()) {
            if (!visualDescription.isEmpty()) {
                visualDescription.append('\n');
            }
            visualDescription.append("时间线：\n").append(analysis.timeline().trim());
        }
        RagResource resource = RagResource.builder()
                .resourceId("res-video-" + hash.substring(0, 12))
                .modality("VIDEO")
                .mimeType(mimeType(fileName))
                .fileName(fileName)
                .storageUri(stored.uri())
                .storageKey(stored.key())
                .caption(visualDescription.toString())
                .ocrText(analysis.ocrText())
                .build();
        return toChunks(resourceBlock(resource), List.of(resource));
    }

    private List<RagChunk> processPdf(
            Path source,
            String fileName,
            String parentDocId,
            RagIngestionProgress progress) throws Exception {
        ResourceContext context = ResourceContext.create(
                properties, storageProvider, visualAnalyzer, progress, parentDocId);
        StringBuilder enriched = new StringBuilder();
        List<RagResource> resources = new ArrayList<>();
        try (PDDocument document = Loader.loadPDF(source.toFile())) {
            PDFRenderer renderer = new PDFRenderer(document);
            for (int pageIndex = 0; pageIndex < document.getNumberOfPages(); pageIndex++) {
                String pageText = extractPageText(document, pageIndex + 1);
                enriched.append("\n\n[第 ").append(pageIndex + 1).append(" 页]\n");
                if (pageText.length() >= Math.max(1, properties.getPageTextMinChars())) {
                    enriched.append(pageText);
                    appendPageImages(
                            context, document.getPage(pageIndex), pageIndex + 1,
                            fileName, enriched, resources);
                } else {
                    // 扫描页：先渲染整页再走视觉模型，避免把页面拆成多个彼此失去布局关系的碎片图。
                    BufferedImage image = renderer.renderImageWithDPI(
                            pageIndex, Math.max(72f, properties.getPageRenderDpi()));
                    byte[] png = png(image);
                    if (!pageText.isBlank()) {
                        enriched.append(pageText).append('\n');
                    }
                    RagResource resource = context.image(
                            png, "image/png", fileName + " 第 " + (pageIndex + 1) + " 页",
                            pageIndex + 1, "扫描文档页面");
                    resources.add(resource);
                    enriched.append('\n').append(resourceBlock(resource));
                }
                if (resources.size() >= properties.getMaxResourcesPerDocument()) {
                    break;
                }
            }
        }
        return toChunks(enriched.toString(), resources);
    }

    private List<RagChunk> processWord(
            Path source,
            String fileName,
            String parentDocId,
            RagIngestionProgress progress) throws Exception {
        List<String> textChunks = new ArrayList<>();
        var documents = new WordReader().read(ReaderInput.fromPath(source.toString())).block();
        if (documents != null) {
            for (var document : documents) {
                String text = document.getMetadata().getContentText();
                if (text != null && !text.isBlank()) {
                    textChunks.add(text);
                }
            }
        }
        StringBuilder enriched = new StringBuilder(String.join("\n\n", textChunks));
        List<RagResource> resources = new ArrayList<>();
        ResourceContext context = ResourceContext.create(
                properties, storageProvider, visualAnalyzer, progress, parentDocId);
        if (!fileName.toLowerCase().endsWith(".docx")) {
            return toChunks(enriched.toString(), List.of());
        }
        try (XWPFDocument document = new XWPFDocument(Files.newInputStream(source))) {
            Map<String, RagResource> unique = new LinkedHashMap<>();
            for (XWPFPictureData picture : document.getAllPictures()) {
                if (resources.size() >= properties.getMaxResourcesPerDocument()) {
                    break;
                }
                byte[] bytes = picture.getData();
                String pictureName = picture.getFileName();
                String hash = RagTextUtils.sha256(bytes);
                RagResource resource = unique.get(hash);
                if (resource == null) {
                    resource = context.image(
                            bytes,
                            picture.getPackagePart().getContentType(),
                            pictureName,
                            null,
                            "Word 文档内嵌图片");
                    unique.put(hash, resource);
                    resources.add(resource);
                }
                enriched.append("\n\n").append(resourceBlock(resource));
            }
        }
        return toChunks(enriched.toString(), resources);
    }

    private void appendPageImages(
            ResourceContext context,
            PDPage page,
            int pageNumber,
            String fileName,
            StringBuilder richText,
            List<RagResource> resources) {
        PDResources pdResources = page.getResources();
        if (pdResources == null) {
            return;
        }
        for (var name : pdResources.getXObjectNames()) {
            if (resources.size() >= properties.getMaxResourcesPerDocument()) {
                return;
            }
            try {
                PDXObject xObject = pdResources.getXObject(name);
                if (!(xObject instanceof PDImageXObject image)) {
                    continue;
                }
                BufferedImage buffered = image.getImage();
                if (buffered == null
                        || (long) buffered.getWidth() * buffered.getHeight()
                        < properties.getMinImagePixels()) {
                    continue;
                }
                RagResource resource = context.image(
                        png(buffered),
                        "image/png",
                        fileName + " 第 " + pageNumber + " 页图片",
                        pageNumber,
                        "PDF 文档第 " + pageNumber + " 页内嵌图片");
                resources.add(resource);
                richText.append("\n\n").append(resourceBlock(resource));
            } catch (Exception ignored) {
                // 单个损坏/受保护图片不能阻断整篇 PDF；其余正文和其他图片继续入库。
            }
        }
    }

    private String extractPageText(PDDocument document, int pageNumber) throws Exception {
        PDFTextStripper stripper = new PDFTextStripper();
        stripper.setStartPage(pageNumber);
        stripper.setEndPage(pageNumber);
        stripper.setSortByPosition(true);
        return stripper.getText(document);
    }

    private List<RagChunk> toChunks(String enrichedText, List<RagResource> resources) {
        if (enrichedText == null || enrichedText.isBlank()) {
            return List.of();
        }
        Map<String, RagResource> byId = new LinkedHashMap<>();
        for (RagResource resource : resources) {
            byId.put(resource.getResourceId(), resource);
        }
        List<String> parts = RagTextUtils.splitText(
                enrichedText,
                ragProperties.getChunkSize(),
                ragProperties.getChunkOverlap());
        List<RagChunk> chunks = new ArrayList<>();
        for (String part : parts) {
            List<RagResource> matched = new ArrayList<>();
            Matcher matcher = RESOURCE_MARKER.matcher(part);
            while (matcher.find()) {
                RagResource resource = byId.get(matcher.group(1));
                if (resource != null && !matched.contains(resource)) {
                    matched.add(resource);
                }
            }
            chunks.add(new RagChunk(part, matched));
        }
        return List.copyOf(chunks);
    }

    private RagResourceStorage requireStorage() {
        RagResourceStorage storage = storageProvider.getIfAvailable();
        if (storage == null) {
            throw new IllegalStateException("当前环境未配置 TOS，无法入库图片或视频资源");
        }
        return storage;
    }

    private String objectKey(String parentDocId, String group, String hash, String extension) {
        String prefix = properties.getTosPrefix() == null
                ? "md-agent-platform/rag-resources"
                : properties.getTosPrefix().replaceAll("/+$", "");
        String suffix = extension == null || extension.isBlank() ? "bin" : extension;
        return prefix + "/" + parentDocId + "/" + group + "/" + hash + "." + suffix;
    }

    private static String resourceBlock(RagResource resource) {
        String text = resource.getCaption();
        if (resource.getOcrText() != null && !resource.getOcrText().isBlank()) {
            if (text != null && !text.isBlank()) {
                text += "\n";
            }
            text = (text == null ? "" : text) + "OCR：" + resource.getOcrText();
        }
        return resourceHeader(resource)
                + (text == null || text.isBlank() ? "" : "\n" + text);
    }

    private static String resourceHeader(RagResource resource) {
        StringBuilder header = new StringBuilder("[[RAG_RESOURCE:")
                .append(resource.getResourceId()).append("]] [")
                .append(resource.getModality()).append("] ")
                .append(resource.getFileName());
        if (resource.getPageNumber() != null) {
            header.append(" 第 ").append(resource.getPageNumber()).append(" 页");
        }
        return header.toString();
    }

    private static byte[] png(BufferedImage image) throws Exception {
        ByteArrayOutputStream output = new ByteArrayOutputStream();
        if (!ImageIO.write(image, "png", output)) {
            throw new IllegalStateException("当前 JVM 不支持 PNG 输出");
        }
        return output.toByteArray();
    }

    private static String sha256(Path path) throws Exception {
        return RagTextUtils.sha256(Files.readAllBytes(path));
    }

    private static String mimeType(String fileName) {
        return switch (RagTextUtils.extension(fileName)) {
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
            default -> "application/octet-stream";
        };
    }

    /**
     * 一次文档入库内的资源上下文，统一处理哈希去重、TOS 持久化和视觉分析。
     */
    private static final class ResourceContext {
        private final RagMultimodalProperties properties;
        private final RagResourceStorage storage;
        private final RagVisualAnalyzer analyzer;
        private final RagIngestionProgress progress;
        private final String parentDocId;

        private ResourceContext(
                RagMultimodalProperties properties,
                RagResourceStorage storage,
                RagVisualAnalyzer analyzer,
                RagIngestionProgress progress,
                String parentDocId) {
            this.properties = properties;
            this.storage = storage;
            this.analyzer = analyzer;
            this.progress = progress;
            this.parentDocId = parentDocId;
        }

        static ResourceContext create(
                RagMultimodalProperties properties,
                ObjectProvider<RagResourceStorage> storageProvider,
                RagVisualAnalyzer analyzer,
                RagIngestionProgress progress,
                String parentDocId) {
            RagResourceStorage storage = storageProvider.getIfAvailable();
            if (storage == null) {
                throw new IllegalStateException("当前环境未配置 TOS，无法入库图片或视频资源");
            }
            return new ResourceContext(
                    properties, storage, analyzer, progress, parentDocId);
        }

        RagResource image(
                byte[] bytes,
                String mimeType,
                String fileName,
                Integer pageNumber,
                String context) {
            String hash = RagTextUtils.sha256(bytes);
            String resourceId = "res-image-" + hash.substring(0, 12);
            String extension = switch (mimeType) {
                case "image/jpeg" -> "jpg";
                case "image/webp" -> "webp";
                case "image/gif" -> "gif";
                case "image/bmp" -> "bmp";
                default -> "png";
            };
            String prefix = properties.getTosPrefix() == null
                    ? "md-agent-platform/rag-resources"
                    : properties.getTosPrefix().replaceAll("/+$", "");
            String key = prefix + "/" + parentDocId + "/images/"
                    + hash + "." + extension;
            RagResourceStorage.StoredResource stored =
                    storage.put(bytes, key, mimeType, fileName);
            String signed = storage.presignedUrl(
                    key, Math.max(300, properties.getPreviewTtlSeconds()));
            RagVisualAnalyzer.RagVisualAnalysis analysis;
            try {
                progress.stage(
                        RagIngestionTaskStatus.ANALYZING_MEDIA,
                        "正在调用视觉模型分析图片：" + fileName);
                analysis = analyzer.analyze(signed, context);
            } catch (RuntimeException error) {
                // 视觉分析失败时不能留下无索引引用的孤立对象；清理失败由外层错误继续上抛。
                try {
                    storage.delete(key);
                } catch (RuntimeException ignored) {
                    // 保留原始分析失败作为更可操作的错误信息。
                }
                throw error;
            }
            return RagResource.builder()
                    .resourceId(resourceId)
                    .modality("IMAGE")
                    .mimeType(mimeType)
                    .fileName(fileName)
                    .storageUri(stored.uri())
                    .storageKey(stored.key())
                    .thumbnailUri(stored.uri())
                    .thumbnailKey(stored.key())
                    .pageNumber(pageNumber)
                    .caption(analysis.caption())
                    .ocrText(analysis.ocrText())
                    .build();
        }
    }
}

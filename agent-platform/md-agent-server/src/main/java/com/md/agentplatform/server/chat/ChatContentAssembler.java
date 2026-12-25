package com.md.agentplatform.server.chat;

import com.md.agentplatform.model.chat.request.ChatContentPart;
import com.md.agentplatform.model.chat.request.ChatRequest;
import io.agentscope.core.message.Base64Source;
import io.agentscope.core.message.ContentBlock;
import io.agentscope.core.message.DocumentBlock;
import io.agentscope.core.message.ImageBlock;
import io.agentscope.core.message.TextBlock;
import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.Base64;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

/**
 * 页面消息 → AgentScope content blocks。
 *
 * <p>文本和附件进入同一个 USER Msg；图片转为 ImageBlock，文档转为 DocumentBlock。
 * 当前协议使用 Base64，避免为首版额外引入附件表和对象存储生命周期。
 */
@Component
public class ChatContentAssembler {

    private static final int MAX_PARTS = 8;
    private static final long MAX_IMAGE_BYTES = 10L * 1024 * 1024;
    private static final long MAX_DOCUMENT_BYTES = 20L * 1024 * 1024;
    private static final long MAX_TOTAL_BYTES = 30L * 1024 * 1024;
    private static final Set<String> IMAGE_MIME_TYPES = Set.of(
            "image/png", "image/jpeg", "image/gif", "image/webp");
    private static final Set<String> DOCUMENT_MIME_TYPES = Set.of(
            "application/pdf",
            "application/msword",
            "application/vnd.openxmlformats-officedocument.wordprocessingml.document",
            "application/vnd.ms-excel",
            "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet",
            "application/vnd.ms-powerpoint",
            "application/vnd.openxmlformats-officedocument.presentationml.presentation",
            "text/plain",
            "text/markdown",
            "text/csv",
            "application/json",
            "application/yaml",
            "text/yaml");
    private static final Map<String, String> MIME_BY_EXTENSION = Map.ofEntries(
            Map.entry("png", "image/png"),
            Map.entry("jpg", "image/jpeg"),
            Map.entry("jpeg", "image/jpeg"),
            Map.entry("gif", "image/gif"),
            Map.entry("webp", "image/webp"),
            Map.entry("pdf", "application/pdf"),
            Map.entry("doc", "application/msword"),
            Map.entry("docx", "application/vnd.openxmlformats-officedocument.wordprocessingml.document"),
            Map.entry("xls", "application/vnd.ms-excel"),
            Map.entry("xlsx", "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet"),
            Map.entry("ppt", "application/vnd.ms-powerpoint"),
            Map.entry("pptx", "application/vnd.openxmlformats-officedocument.presentationml.presentation"),
            Map.entry("txt", "text/plain"),
            Map.entry("md", "text/markdown"),
            Map.entry("csv", "text/csv"),
            Map.entry("json", "application/json"),
            Map.entry("yaml", "text/yaml"),
            Map.entry("yml", "text/yaml"));

    public List<ContentBlock> assemble(ChatRequest request) {
        if (request == null) {
            throw new IllegalArgumentException("对话请求不能为空");
        }
        List<ChatContentPart> parts = request.parts() == null ? List.of() : request.parts();
        if (parts.size() > MAX_PARTS) {
            throw new IllegalArgumentException("单条消息最多包含 " + MAX_PARTS + " 个附件或文本片段");
        }

        List<ContentBlock> blocks = new ArrayList<>();
        if (request.message() != null && !request.message().isBlank()) {
            blocks.add(TextBlock.builder().text(request.message()).build());
        }

        long totalBytes = 0;
        for (ChatContentPart part : parts) {
            if (part == null) {
                continue;
            }
            String type = normalized(part.type()).toUpperCase(Locale.ROOT);
            switch (type) {
                case "TEXT" -> {
                    if (part.text() != null && !part.text().isBlank()) {
                        blocks.add(TextBlock.builder().text(part.text()).build());
                    }
                }
                case "IMAGE" -> {
                    byte[] bytes = decode(part);
                    requireSize(bytes.length, MAX_IMAGE_BYTES, "图片");
                    totalBytes += bytes.length;
                    String mimeType = resolveMimeType(part);
                    if (!IMAGE_MIME_TYPES.contains(mimeType)) {
                        throw new IllegalArgumentException("不支持的图片格式: " + mimeType);
                    }
                    blocks.add(ImageBlock.builder()
                            .source(new Base64Source(mimeType, encodedData(part.data())))
                            .build());
                }
                case "DOCUMENT" -> {
                    byte[] bytes = decode(part);
                    requireSize(bytes.length, MAX_DOCUMENT_BYTES, "文档");
                    totalBytes += bytes.length;
                    String mimeType = resolveMimeType(part);
                    if (!DOCUMENT_MIME_TYPES.contains(mimeType)) {
                        throw new IllegalArgumentException("不支持的文档格式: " + mimeType);
                    }
                    blocks.add(DocumentBlock.builder()
                            .source(new Base64Source(mimeType, encodedData(part.data())))
                            .id(safeId(part.id()))
                            .name(safeName(part.name()))
                            .mimeType(mimeType)
                            .sizeBytes((long) bytes.length)
                            .build());
                }
                case "" -> {
                    // 空片段忽略，由最终 blocks 是否为空决定请求是否合法。
                }
                default -> throw new IllegalArgumentException("不支持的消息类型: " + type);
            }
            if (totalBytes > MAX_TOTAL_BYTES) {
                throw new IllegalArgumentException("附件总大小不能超过 30MB");
            }
        }
        if (blocks.isEmpty()) {
            throw new IllegalArgumentException("消息内容不能为空");
        }
        return List.copyOf(blocks);
    }

    private static byte[] decode(ChatContentPart part) {
        String data = encodedData(part.data());
        try {
            return Base64.getDecoder().decode(data);
        } catch (IllegalArgumentException e) {
            throw new IllegalArgumentException("附件 Base64 内容非法");
        }
    }

    private static String encodedData(String raw) {
        if (raw == null || raw.isBlank()) {
            throw new IllegalArgumentException("附件数据不能为空");
        }
        int comma = raw.indexOf(',');
        return raw.startsWith("data:") && comma >= 0 ? raw.substring(comma + 1) : raw;
    }

    /** 归档与内容装配共用同一套 MIME 推断，避免历史附件的 Content-Type 退化成 octet-stream。 */
    static String resolveMimeType(ChatContentPart part) {
        String mimeType = normalized(part.mimeType());
        if (!mimeType.isBlank()) {
            return mimeType;
        }
        String name = safeName(part.name());
        int dot = name.lastIndexOf('.');
        String extension = dot < 0 ? "" : name.substring(dot + 1).toLowerCase(Locale.ROOT);
        return MIME_BY_EXTENSION.getOrDefault(extension, "");
    }

    private static void requireSize(long size, long limit, String label) {
        if (size <= 0) {
            throw new IllegalArgumentException(label + "内容不能为空");
        }
        if (size > limit) {
            throw new IllegalArgumentException(label + "大小不能超过 " + limit / 1024 / 1024 + "MB");
        }
    }

    private static String safeId(String raw) {
        return raw != null && raw.matches("[A-Za-z0-9_-]{1,128}")
                ? raw : UUID.randomUUID().toString().replace("-", "");
    }

    private static String safeName(String raw) {
        if (raw == null || raw.isBlank()) {
            return "document";
        }
        String normalized = raw.replace('\\', '/');
        int slash = normalized.lastIndexOf('/');
        String name = slash < 0 ? normalized : normalized.substring(slash + 1);
        return name.isBlank() ? "document" : name;
    }

    private static String normalized(String raw) {
        return raw == null ? "" : raw.trim().toLowerCase(Locale.ROOT);
    }
}

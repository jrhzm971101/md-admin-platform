package com.md.agentplatform.server.chat;

import com.md.agentplatform.server.config.SandboxProperties;
import io.agentscope.core.agent.RuntimeContext;
import io.agentscope.core.message.Base64Source;
import io.agentscope.core.message.ContentBlock;
import io.agentscope.core.message.DocumentBlock;
import io.agentscope.core.message.Msg;
import io.agentscope.core.message.TextBlock;
import io.agentscope.core.middleware.AgentInput;
import io.agentscope.harness.agent.sandbox.ExecResult;
import io.agentscope.harness.agent.sandbox.Sandbox;
import io.agentscope.harness.agent.sandbox.SandboxFileTransfer;
import org.apache.pdfbox.Loader;
import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.pdfbox.text.PDFTextStripper;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.web.server.ResponseStatusException;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Base64;
import java.util.List;
import java.util.Locale;
import java.util.UUID;

/**
 * 把聊天里的文档附件投影到 Harness 沙箱工作区。
 *
 * <p>模型侧 DocumentBlock 适合原生支持 PDF 的供应商，但当前 Harness 模型通常只把它
 * 当成 inline base64 元数据，沙箱文件工具看不到附件。这里在 Agent 执行前把字节落到
 * {@code /workspace/uploads/<attachmentId>/}，PDF 还额外提取一份文本旁路文件，随后把
 * DocumentBlock 替换成带绝对路径的 TextBlock，让 read_file / execute 可以直接处理。
 */
@Service
public class ChatAttachmentSandboxService {

    private static final Logger log = LoggerFactory.getLogger(ChatAttachmentSandboxService.class);
    private static final String UPLOAD_DIR = "uploads";

    private final SandboxProperties sandboxProperties;

    public ChatAttachmentSandboxService(SandboxProperties sandboxProperties) {
        this.sandboxProperties = sandboxProperties;
    }

    public AgentInput materialize(Sandbox sandbox, RuntimeContext ctx, AgentInput input) {
        if (sandbox == null || input == null || input.msgs() == null || input.msgs().isEmpty()) {
            return input;
        }
        if (!(sandbox instanceof SandboxFileTransfer transfer)) {
            // 当前沙箱不支持文件传输时保留原始 DocumentBlock，不能静默丢掉附件。
            return input;
        }
        List<Msg> rewrittenMessages = new ArrayList<>(input.msgs().size());
        boolean anyRewritten = false;
        for (Msg message : input.msgs()) {
            if (message == null || message.getContent().isEmpty()) {
                rewrittenMessages.add(message);
                continue;
            }
            List<ContentBlock> rewrittenBlocks = new ArrayList<>(message.getContent().size());
            boolean messageRewritten = false;
            for (ContentBlock block : message.getContent()) {
                if (block instanceof DocumentBlock document
                        && document.getSource() instanceof Base64Source source) {
                    rewrittenBlocks.add(TextBlock.builder()
                            .text(materializeDocument(
                                    sandbox, transfer, ctx, document, source))
                            .build());
                    messageRewritten = true;
                    anyRewritten = true;
                } else {
                    rewrittenBlocks.add(block);
                }
            }
            rewrittenMessages.add(messageRewritten
                    ? message.withContent(List.copyOf(rewrittenBlocks))
                    : message);
        }
        return anyRewritten ? new AgentInput(List.copyOf(rewrittenMessages)) : input;
    }

    private String materializeDocument(
            Sandbox sandbox,
            SandboxFileTransfer transfer,
            RuntimeContext ctx,
            DocumentBlock document,
            Base64Source source) {
        byte[] bytes;
        try {
            bytes = Base64.getDecoder().decode(source.getData());
        } catch (IllegalArgumentException error) {
            throw new ResponseStatusException(
                    HttpStatus.BAD_REQUEST, "文档附件内容无效，请重新上传", error);
        }
        String fileName = safeFileName(document.getName());
        String attachmentId = safeSegment(document.getId());
        String root = trimTrailingSlash(sandboxProperties.getWorkspaceRoot());
        String directory = root + "/" + UPLOAD_DIR + "/" + attachmentId;
        String absolutePath = directory + "/" + fileName;

        ensureDirectory(sandbox, ctx, directory);
        upload(transfer, absolutePath, bytes);

        StringBuilder guidance = new StringBuilder();
        guidance.append("用户上传了文档「").append(fileName).append("」。\n");
        guidance.append("原文件已保存到沙箱工作区：").append(absolutePath).append("\n");

        if ("application/pdf".equalsIgnoreCase(document.getMimeType())) {
            String extracted = extractPdfText(bytes, fileName);
            if (extracted != null && !extracted.isBlank()) {
                String textPath = directory + "/" + fileName + ".extracted.txt";
                upload(transfer, textPath, extracted.getBytes(StandardCharsets.UTF_8));
                guidance.append("已自动提取 PDF 文本并保存到：").append(textPath).append("\n");
                guidance.append("请优先使用 read_file 或 execute 读取该文本文件；"
                        + "需要核对页面、表格或图片时再检查原 PDF。\n");
            } else {
                guidance.append("未能自动提取文本内容，该 PDF 可能是扫描件、已加密或格式特殊；"
                        + "请检查原文件，必要时向用户说明。\n");
            }
        } else {
            guidance.append("请使用沙箱文件工具读取该文件。\n");
        }
        return guidance.toString().trim();
    }

    private static void ensureDirectory(Sandbox sandbox, RuntimeContext ctx, String directory) {
        try {
            ExecResult result = sandbox.exec(
                    ctx == null ? RuntimeContext.empty() : ctx,
                    "mkdir -p -- " + shellQuote(directory),
                    10);
            if (result == null || !result.ok()) {
                throw new ResponseStatusException(
                        HttpStatus.BAD_GATEWAY, "附件暂时无法写入沙箱，请稍后重试");
            }
        } catch (ResponseStatusException error) {
            throw error;
        } catch (Exception error) {
            throw new ResponseStatusException(
                    HttpStatus.BAD_GATEWAY, "附件暂时无法写入沙箱，请稍后重试", error);
        }
    }

    private static void upload(SandboxFileTransfer transfer, String path, byte[] bytes) {
        try {
            if (!transfer.supportsFileTransfer(path)) {
                throw new ResponseStatusException(
                        HttpStatus.BAD_GATEWAY, "当前沙箱不支持文件上传，请稍后重试");
            }
            transfer.uploadFile(path, bytes);
        } catch (ResponseStatusException error) {
            throw error;
        } catch (Exception error) {
            throw new ResponseStatusException(
                    HttpStatus.BAD_GATEWAY, "附件写入沙箱失败，请稍后重试", error);
        }
    }

    private static String extractPdfText(byte[] bytes, String fileName) {
        try (PDDocument document = Loader.loadPDF(bytes)) {
            PDFTextStripper stripper = new PDFTextStripper();
            stripper.setSortByPosition(true);
            String text = stripper.getText(document);
            return text == null ? "" : text.trim();
        } catch (Exception | OutOfMemoryError error) {
            log.warn("[ChatAttachment] PDF 文本预提取失败 file={}: {}",
                    fileName, error.getClass().getSimpleName());
            return null;
        }
    }

    private static String safeFileName(String raw) {
        String normalized = raw == null ? "" : raw.replace('\\', '/');
        int slash = normalized.lastIndexOf('/');
        String name = slash < 0 ? normalized : normalized.substring(slash + 1);
        name = name.replaceAll("[\\p{Cntrl}]", "_").trim();
        if (name.isBlank() || ".".equals(name) || "..".equals(name)) {
            return "document";
        }
        return name.length() <= 180 ? name : name.substring(name.length() - 180);
    }

    private static String safeSegment(String raw) {
        return raw != null && raw.matches("[A-Za-z0-9_-]{1,128}")
                ? raw
                : UUID.randomUUID().toString().replace("-", "");
    }

    private static String trimTrailingSlash(String value) {
        if (value == null || value.isBlank()) {
            return "/workspace";
        }
        String trimmed = value.trim();
        while (trimmed.length() > 1 && trimmed.endsWith("/")) {
            trimmed = trimmed.substring(0, trimmed.length() - 1);
        }
        return trimmed;
    }

    private static String shellQuote(String value) {
        return "'" + value.replace("'", "'\"'\"'") + "'";
    }
}

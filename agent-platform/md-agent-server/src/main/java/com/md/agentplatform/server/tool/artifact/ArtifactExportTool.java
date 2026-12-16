package com.md.agentplatform.server.tool.artifact;

import com.fasterxml.jackson.databind.node.ObjectNode;
import com.md.agentplatform.model.chat.response.ChatArtifactView;
import com.md.agentplatform.server.agent.PlatformTool;
import com.md.agentplatform.server.artifact.ArtifactException;
import com.md.agentplatform.server.artifact.ArtifactService;
import com.md.agentplatform.server.artifact.ArtifactToolContext;
import com.md.agentplatform.server.config.ArtifactProperties;
import com.md.agentplatform.server.config.SandboxProperties;
import com.md.agentplatform.server.util.JsonUtil;
import io.agentscope.core.agent.RuntimeContext;
import io.agentscope.core.tool.Tool;
import io.agentscope.core.tool.ToolParam;
import io.agentscope.harness.agent.sandbox.Sandbox;
import io.agentscope.harness.agent.sandbox.SandboxAcquireResult;
import io.agentscope.harness.agent.sandbox.SandboxFileTransfer;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Component;

import java.nio.charset.StandardCharsets;
import java.util.List;

/**
 * 让 Agent 把已经整理好的内容直接导出成可下载文件。
 *
 * <p>工具只接受内容和展示文件名。文件归属、存储位置、MIME、状态和下载地址全部由
 * 平台根据可信运行上下文产生，模型无法伪造。
 */
@Component
@PlatformTool
@ConditionalOnProperty(
        prefix = "agent-platform.sandbox",
        name = "enabled",
        havingValue = "true",
        matchIfMissing = true)
@ConditionalOnProperty(
        prefix = "agent-platform.artifacts",
        name = "enabled",
        havingValue = "true",
        matchIfMissing = true)
public class ArtifactExportTool {

    private static final String TEXT_MIME = "text/plain; charset=utf-8";
    private static final String JSON_MIME = "application/json; charset=utf-8";
    private static final String CSV_MIME = "text/csv; charset=utf-8";

    private final ArtifactService artifacts;
    private final SandboxProperties sandboxProperties;
    private final ArtifactProperties artifactProperties;

    public ArtifactExportTool(
            ArtifactService artifacts,
            SandboxProperties sandboxProperties,
            ArtifactProperties artifactProperties) {
        this.artifacts = artifacts;
        this.sandboxProperties = sandboxProperties;
        this.artifactProperties = artifactProperties;
    }

    @Tool(
            name = "artifact-export-text",
            description = """
                    把文本内容保存为对话文件，前端会显示可下载文件卡片。
                    当用户明确要求 txt、文本附件或文件下载时使用；不要把文件正文以 Base64 返回。
                    fileName 只填展示文件名，扩展名由平台规范为 .txt。
                    """,
            readOnly = false)
    public String exportText(
            @ToolParam(name = "fileName", description = "展示文件名，例如：运维结论.txt", required = true)
            String fileName,
            @ToolParam(name = "content", description = "要写入文件的完整文本", required = true)
            String content,
            ArtifactToolContext context) {
        try {
            if (content == null) {
                throw new ArtifactException(ArtifactException.Kind.INVALID, "文本内容不能为空");
            }
            return success(artifacts.createExport(
                    context,
                    "artifact-export-text",
                    fileName,
                    ".txt",
                    TEXT_MIME,
                    content.getBytes(StandardCharsets.UTF_8)));
        } catch (ArtifactException error) {
            return failure(error.getMessage());
        }
    }

    @Tool(
            name = "artifact-export-json",
            description = """
                    把合法 JSON 保存为 .json 文件。json 参数必须是一段可解析的 JSON 文本；
                    平台会先校验再美化输出。fileName 只填展示文件名。
                    """,
            readOnly = false)
    public String exportJson(
            @ToolParam(name = "fileName", description = "展示文件名，例如：巡检结果.json", required = true)
            String fileName,
            @ToolParam(name = "json", description = "合法 JSON 文本", required = true)
            String json,
            ArtifactToolContext context) {
        try {
            if (json == null || json.isBlank()) {
                throw new ArtifactException(ArtifactException.Kind.INVALID, "JSON 内容不能为空");
            }
            String normalized = JsonUtil.toTree(JsonUtil.parse(json)).toPrettyString();
            return success(artifacts.createExport(
                    context,
                    "artifact-export-json",
                    fileName,
                    ".json",
                    JSON_MIME,
                    normalized.getBytes(StandardCharsets.UTF_8)));
        } catch (IllegalArgumentException error) {
            return failure("JSON 内容不合法");
        } catch (ArtifactException error) {
            return failure(error.getMessage());
        }
    }

    @Tool(
            name = "artifact-export-csv",
            description = """
                    把表格保存为 .csv 文件。headers 是列名数组，rows 是二维字符串数组，
                    每一行的列数必须与 headers 一致。平台会按 CSV 规则转义，并对公式前缀做文本防护。
                    """,
            readOnly = false)
    public String exportCsv(
            @ToolParam(name = "fileName", description = "展示文件名，例如：资源清单.csv", required = true)
            String fileName,
            @ToolParam(name = "headers", description = "列名字符串数组", required = true)
            List<String> headers,
            @ToolParam(name = "rows", description = "二维字符串数组；每行列数与 headers 一致", required = true)
            List<List<String>> rows,
            ArtifactToolContext context) {
        try {
            String csv = csv(headers, rows);
            return success(artifacts.createExport(
                    context,
                    "artifact-export-csv",
                    fileName,
                    ".csv",
                    CSV_MIME,
                    csv.getBytes(StandardCharsets.UTF_8)));
        } catch (ArtifactException error) {
            return failure(error.getMessage());
        } catch (IllegalArgumentException error) {
            return failure(error.getMessage());
        }
    }

    /**
     * 把沙箱或工作区内生成的任意文件上传到 TOS，并返回可直链下载的地址。
     *
     * <p>解决 execute/write_file 生成 xlsx、md、pdf 等文件后没有产物登记的问题；
     * 二进制文件不经过模型，直接由沙箱文件 API 读取字节后上传。
     */
    @Tool(
            name = "artifact-upload-file",
            description = """
                    把沙箱 /workspace 或 /workspace/子目录中的任意文件上传到对象存储，生成对话文件卡片和可直接下载的 TOS 链接。
                    当 execute/write_file 等工具已经生成了 xlsx、md、csv、pdf、zip 等文件，或用户要求下载任意文件时使用。
                    path 填沙箱内文件路径（如 /workspace/报告.xlsx 或 报告.xlsx）；fileName 可选，默认使用原文件名。
                    不要用 base64 把二进制内容返回给模型。
                    """,
            readOnly = false)
    public String uploadFile(
            @ToolParam(name = "path", description = "沙箱内文件路径；绝对路径需在 /workspace 下，或传相对 /workspace 的路径", required = true)
            String path,
            @ToolParam(name = "fileName", description = "展示文件名；为空时使用文件本身的名字", required = false)
            String fileName,
            ArtifactToolContext context,
            RuntimeContext runtimeContext) {
        try {
            byte[] content = readSandboxFile(runtimeContext, path);
            if (content.length > artifactProperties.getMaxFileBytes()) {
                throw new ArtifactException(ArtifactException.Kind.QUOTA,
                        "文件超过单文件大小上限（" + artifactProperties.getMaxFileBytes() + " 字节）");
            }
            String displayName = fileName == null || fileName.isBlank()
                    ? baseName(path)
                    : fileName;
            return success(artifacts.createUploadedFile(
                    context, "artifact-upload-file", displayName, content));
        } catch (ArtifactException error) {
            return failure(error.getMessage());
        } catch (Exception error) {
            return failure("读取或上传文件失败: "
                    + (error.getMessage() == null ? error.getClass().getSimpleName() : error.getMessage()));
        }
    }

    private byte[] readSandboxFile(RuntimeContext runtimeContext, String rawPath) throws Exception {
        if (runtimeContext == null) {
            throw new ArtifactException(ArtifactException.Kind.INVALID, "当前调用缺少运行时上下文，无法读取沙箱文件");
        }
        SandboxAcquireResult acquired = runtimeContext.get(SandboxAcquireResult.class);
        if (acquired == null || acquired.getSandbox() == null || acquired.isReleased()) {
            throw new ArtifactException(ArtifactException.Kind.INVALID, "当前没有活动沙箱，无法读取文件");
        }
        Sandbox sandbox = acquired.getSandbox();
        if (!(sandbox instanceof SandboxFileTransfer transfer)) {
            throw new ArtifactException(ArtifactException.Kind.INVALID, "当前沙箱不支持文件读取");
        }
        String absolutePath = normalizeWorkspacePath(rawPath);
        if (!transfer.supportsFileTransfer(absolutePath)) {
            throw new ArtifactException(ArtifactException.Kind.INVALID,
                    "只能上传工作区 /workspace 内的文件: " + rawPath);
        }
        try {
            return transfer.downloadFile(absolutePath);
        } catch (Exception error) {
            throw new ArtifactException(ArtifactException.Kind.UNAVAILABLE,
                    "读取沙箱文件失败: " + (error.getMessage() == null
                            ? error.getClass().getSimpleName() : error.getMessage()), error);
        }
    }

    private String normalizeWorkspacePath(String rawPath) {
        if (rawPath == null || rawPath.isBlank()) {
            throw new ArtifactException(ArtifactException.Kind.INVALID, "文件路径不能为空");
        }
        String root = sandboxProperties.getWorkspaceRoot() == null
                ? "/workspace" : sandboxProperties.getWorkspaceRoot().trim();
        while (root.length() > 1 && root.endsWith("/")) {
            root = root.substring(0, root.length() - 1);
        }
        if (!root.startsWith("/")) {
            root = "/" + root;
        }
        String path = rawPath.trim().replace('\\', '/');
        if (!path.startsWith("/")) {
            path = root + "/" + path;
        }
        java.util.ArrayList<String> segments = new java.util.ArrayList<>();
        for (String part : path.split("/")) {
            if (part.isEmpty() || ".".equals(part)) {
                continue;
            }
            if ("..".equals(part)) {
                throw new ArtifactException(ArtifactException.Kind.INVALID, "文件路径不允许包含 ..");
            }
            segments.add(part);
        }
        String normalized = "/" + String.join("/", segments);
        if (!normalized.startsWith(root + "/") || normalized.equals(root)) {
            throw new ArtifactException(ArtifactException.Kind.INVALID,
                    "只能上传工作区 " + root + " 内的文件: " + rawPath);
        }
        return normalized;
    }

    private static String baseName(String path) {
        String normalized = path == null ? "" : path.trim().replace('\\', '/');
        int slash = normalized.lastIndexOf('/');
        return slash >= 0 ? normalized.substring(slash + 1) : normalized;
    }

    static String csv(List<String> headers, List<List<String>> rows) {
        if (headers == null || headers.isEmpty()) {
            throw new IllegalArgumentException("CSV 至少需要一列表头");
        }
        if (rows == null) {
            rows = List.of();
        }
        if (rows.size() > 100_000) {
            throw new IllegalArgumentException("CSV 行数不能超过 100000");
        }
        StringBuilder out = new StringBuilder();
        appendRow(out, headers);
        for (List<String> row : rows) {
            if (row == null || row.size() != headers.size()) {
                throw new IllegalArgumentException("CSV 每一行的列数必须与表头一致");
            }
            appendRow(out, row);
        }
        return out.toString();
    }

    private static void appendRow(StringBuilder out, List<String> row) {
        for (int i = 0; i < row.size(); i++) {
            if (i > 0) {
                out.append(',');
            }
            String cell = row.get(i) == null ? "" : row.get(i);
            String trimmed = cell.stripLeading();
            if (!trimmed.isEmpty() && "=+-@".contains(trimmed.substring(0, 1))) {
                cell = "'" + cell;
            }
            if (cell.indexOf(',') >= 0 || cell.indexOf('"') >= 0
                    || cell.indexOf('\n') >= 0 || cell.indexOf('\r') >= 0) {
                out.append('"').append(cell.replace("\"", "\"\"")).append('"');
            } else {
                out.append(cell);
            }
        }
        out.append("\r\n");
    }

    private static String success(ChatArtifactView artifact) {
        ObjectNode result = JsonUtil.newObject();
        result.put("success", true);
        result.put("artifactId", artifact.artifactId());
        result.put("fileName", artifact.fileName());
        result.put("mimeType", artifact.mimeType());
        result.put("sizeBytes", artifact.sizeBytes());
        result.put("sha256", artifact.sha256());
        result.put("downloadUrl", artifact.downloadUrl());
        result.put("message", "文件已生成，可直接在回答下方下载");
        return JsonUtil.stringify(result);
    }

    private static String failure(String message) {
        ObjectNode result = JsonUtil.newObject();
        result.put("success", false);
        result.put("error", message == null || message.isBlank() ? "文件生成失败" : message);
        return JsonUtil.stringify(result);
    }
}

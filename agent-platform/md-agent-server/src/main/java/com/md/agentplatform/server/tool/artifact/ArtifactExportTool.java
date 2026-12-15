package com.md.agentplatform.server.tool.artifact;

import com.fasterxml.jackson.databind.node.ObjectNode;
import com.md.agentplatform.model.chat.response.ChatArtifactView;
import com.md.agentplatform.server.agent.PlatformTool;
import com.md.agentplatform.server.artifact.ArtifactException;
import com.md.agentplatform.server.artifact.ArtifactService;
import com.md.agentplatform.server.artifact.ArtifactToolContext;
import com.md.agentplatform.server.util.JsonUtil;
import io.agentscope.core.tool.Tool;
import io.agentscope.core.tool.ToolParam;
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

    public ArtifactExportTool(ArtifactService artifacts) {
        this.artifacts = artifacts;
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

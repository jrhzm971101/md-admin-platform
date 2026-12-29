package com.md.agentplatform.server.agent.middleware;

import io.agentscope.core.event.ToolResultEndEvent;
import io.agentscope.core.message.ToolUseBlock;
import reactor.core.publisher.SignalType;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/** 工具入参、动作摘要、结果文本与派发结果解析。全部是确定性纯函数。 */
final class TraceToolPayloads {

    private static final int ACTION_MAX = 100;

    private final TracePayloadFormatter formatter;

    TraceToolPayloads(TracePayloadFormatter formatter) {
        this.formatter = formatter;
    }

    Map<String, Object> callInput(List<ToolUseBlock> calls, String callId) {
        Map<String, Object> summary = new LinkedHashMap<>();
        summary.put("toolCallId", TracePayloadFormatter.shortId(callId));
        for (ToolUseBlock call : calls) {
            if (call != null && callId != null && callId.equals(call.getId())) {
                summary.put("tool", call.getName());
                summary.put("args", formatter.digest(
                        TracePayloadFormatter.toJson(call.getInput()),
                        formatter.argsChars()));
                return summary;
            }
        }
        return summary;
    }

    static String argText(ToolUseBlock call, String key) {
        if (call == null || call.getInput() == null) {
            return null;
        }
        Object value = call.getInput().get(key);
        return value instanceof String text && !text.isBlank() ? text.trim() : null;
    }

    String describeAction(ToolUseBlock call) {
        if (call == null || call.getName() == null) {
            return "";
        }
        String name = call.getName();
        Map<String, Object> input = call.getInput() == null ? Map.of() : call.getInput();
        return switch (name) {
            case "execute" -> value("执行命令：", first(input,
                    "command", "cmd", "script", "code", "shell"));
            case "read_file" -> value("读取文件：", first(input,
                    "path", "file_path", "filePath", "filename"));
            case "write_file" -> value("写入文件：", first(input,
                    "path", "file_path", "filePath", "filename"));
            case "edit_file" -> value("修改文件：", first(input,
                    "path", "file_path", "filePath", "filename"));
            case "list_files" -> {
                String path = first(input, "path", "dir", "directory");
                yield path == null ? "查看目录" : "查看目录：" + actionText(path);
            }
            case "glob_files", "grep_files" -> {
                String pattern = first(input, "pattern", "query", "keyword");
                String path = first(input, "path", "dir", "directory");
                if (pattern == null) yield "";
                yield "搜索：" + actionText(pattern)
                        + (path == null ? "" : "（" + actionText(path) + "）");
            }
            case "web_search", "memory_search" ->
                    value("搜索：", first(input, "query", "keyword", "q"));
            case "web_fetch" -> value("访问网页：", first(input, "url", "uri"));
            case "agent_spawn", "agent_send" -> {
                String target = first(input, "agent_id", "agentId", "targetAgent", "agent");
                String task = first(input, "task", "message", "prompt");
                if (target == null && task == null) yield "";
                String prefix = "agent_spawn".equals(name) ? "委派给 " : "发送任务给 ";
                yield actionText(prefix + (target == null ? "子 Agent" : target)
                        + (task == null ? "" : "：" + task));
            }
            case "task_output", "task_list" ->
                    value("读取子 Agent 任务：", first(input, "task_id", "taskId"));
            case "wait_async_results" -> "等待子 Agent 返回结果";
            case "load_skill_through_path" ->
                    value("加载技能：", first(input, "skillId", "skill_id"));
            default -> genericActionSummary(input);
        };
    }

    /**
     * 没有专用文案的工具，也从入参提取 1～3 个最有辨识度的简单字段。
     * 不递归展开对象、不输出长数组；统一走标题脱敏与截断。
     */
    private static String genericActionSummary(Map<String, Object> input) {
        if (input == null || input.isEmpty()) {
            return "";
        }
        List<String> preferred = List.of(
                "environment", "env", "namespace", "cluster", "project", "projectId",
                "repository", "repo", "path", "file_path", "url", "method", "action",
                "query", "name", "channel", "channelId", "userId", "message", "task",
                "command");
        LinkedHashSet<String> keys = new LinkedHashSet<>(preferred);
        keys.addAll(input.keySet());
        ArrayList<String> parts = new ArrayList<>();
        for (String key : keys) {
            if (key == null || key.isBlank() || !input.containsKey(key)) {
                continue;
            }
            Object raw = input.get(key);
            String text;
            if (raw instanceof String value) {
                text = value;
            } else if (raw instanceof Number || raw instanceof Boolean) {
                text = String.valueOf(raw);
            } else {
                continue;
            }
            if (text.isBlank()) {
                continue;
            }
            parts.add(key + "=" + (isSensitiveKey(key) ? "***" : actionText(text)));
            if (parts.size() >= 3) {
                break;
            }
        }
        return parts.isEmpty() ? "" : "参数 " + String.join("，", parts);
    }

    private static boolean isSensitiveKey(String key) {
        if (key == null) {
            return false;
        }
        return SENSITIVE_KEY.matcher(key.trim().toLowerCase(Locale.ROOT)).find();
    }

    String subagentTitle(String targetAgent, String label) {
        StringBuilder title = new StringBuilder("子 agent 派发 · ")
                .append(targetAgent == null ? "未知目标" : targetAgent);
        if (label != null) {
            title.append(" · ").append(formatter.digestLabel(label));
        }
        return title.toString();
    }

    Map<String, Object> resultOutput(ToolResultEndEvent end, String text,
                                     List<String> dataBlocks) {
        Map<String, Object> output = new LinkedHashMap<>();
        output.put("state", String.valueOf(end.getState()));
        output.put("resultLength", text == null ? 0 : text.length());
        output.put("result", formatter.digestText(text));
        output.put("dataBlocks", dataBlocks == null ? List.of() : dataBlocks);
        return output;
    }

    static boolean hasBusinessError(String text) {
        if (text == null || text.isBlank()) {
            return false;
        }
        String trimmed = text.trim();
        // 平台内工具统一把可预期业务失败包装成 "[tool] ❌ ..." 返回，框架只看到
        // handler 正常返回，因此这里必须补识别，否则链路会把“未找到工作区/推送失败”
        // 错标成 SUCCESS。
        int prefixEnd = trimmed.startsWith("[") ? trimmed.indexOf(']') : -1;
        if (prefixEnd > 1) {
            String body = trimmed.substring(prefixEnd + 1).strip();
            if (body.startsWith("❌")
                    || body.contains("失败:")
                    || body.contains("失败：")
                    || body.contains("错误:")
                    || body.contains("错误：")) {
                return true;
            }
        }
        String compact = text.replace(" ", "").replace("\n", "").replace("\r", "");
        int at = compact.indexOf("\"errcode\":");
        if (at < 0) {
            return false;
        }
        int start = at + "\"errcode\":".length();
        int end = start;
        while (end < compact.length() && Character.isDigit(compact.charAt(end))) {
            end += 1;
        }
        if (end == start) {
            return false;
        }
        try {
            return Long.parseLong(compact.substring(start, end)) != 0L;
        } catch (NumberFormatException ignored) {
            return false;
        }
    }

    static String decodeToolText(String text) {
        if (text == null || text.length() < 2) {
            return text;
        }
        String trimmed = text.trim();
        if (trimmed.length() < 2 || trimmed.charAt(0) != '"') {
            return text;
        }
        String body = trimmed.substring(1);
        if (body.endsWith("\"")) {
            body = body.substring(0, body.length() - 1);
        }
        StringBuilder out = new StringBuilder(body.length());
        boolean unescaped = false;
        for (int i = 0; i < body.length(); i += 1) {
            char ch = body.charAt(i);
            if (ch != '\\' || i + 1 >= body.length()) {
                out.append(ch);
                continue;
            }
            char next = body.charAt(++i);
            switch (next) {
                case 'n' -> {
                    out.append('\n');
                    unescaped = true;
                }
                case 'r' -> {
                    out.append('\r');
                    unescaped = true;
                }
                case 't' -> {
                    out.append('\t');
                    unescaped = true;
                }
                case '"' -> {
                    out.append('"');
                    unescaped = true;
                }
                case '\\' -> {
                    out.append('\\');
                    unescaped = true;
                }
                default -> out.append('\\').append(next);
            }
        }
        return unescaped ? out.toString() : text;
    }

    /**
     * 从框架固定格式的结果头里取 key: value。遇到 reply: 即停，并取最后一个匹配值，
     * 避免子 Agent 正文里的同名字段污染派发结论。
     */
    static String lineValue(String text, String key) {
        if (text == null || text.isEmpty()) {
            return null;
        }
        String prefix = key + ":";
        String found = null;
        for (String raw : text.split("\n")) {
            String line = raw.trim();
            if ("reply:".equals(line)) {
                break;
            }
            if (line.startsWith(prefix)) {
                String value = line.substring(prefix.length()).trim();
                found = value.isEmpty() ? null : value;
            }
        }
        return found;
    }

    static String signalState(SignalType signal) {
        if (signal == SignalType.ON_COMPLETE) return "SUCCESS";
        if (signal == SignalType.CANCEL) return "CANCELLED";
        return "ERROR";
    }

    private static String value(String prefix, String raw) {
        return raw == null ? "" : prefix + actionText(raw);
    }

    private static String first(Map<String, Object> input, String... keys) {
        for (String key : keys) {
            Object value = input.get(key);
            if (value instanceof String text && !text.isBlank()) {
                return text.trim();
            }
            if (value instanceof Number number) {
                return String.valueOf(number);
            }
        }
        return null;
    }

    static String actionText(String raw) {
        String value = raw == null ? "" : raw.replace("\r", " ").replace("\n", " ").trim();
        value = value.replaceAll(
                "(?i)(password|passwd|token|secret|apikey|api_key|access[_-]?key"
                        + "|authorization|credential|cookie)"
                        + "\\s*[=:]\\s*[^\\s,;，；]+",
                "$1=***");
        return value.length() > ACTION_MAX ? value.substring(0, ACTION_MAX) + "…" : value;
    }

    private static final java.util.regex.Pattern SENSITIVE_KEY = java.util.regex.Pattern.compile(
            "(password|passwd|token|secret|apikey|api_key|access[_-]?key"
                    + "|authorization|credential|cookie)");
}

package com.md.agentplatform.server.agent.middleware;

import java.util.Locale;
import java.util.Set;
import java.util.regex.Pattern;

/**
 * 判断一次工具调用是否值得作为“关键进展”反馈给用户、并在轨迹中单独保留。
 *
 * <p>对话页需要的是阶段性进展，而不是完整执行日志。读取、搜索、轮询等待这类高频工具
 * 只计入折叠统计；真正改变状态、跨过交付节点或命令本身属于构建 / 测试 / Git / 部署的调用，
 * 才作为关键节点单独展示。
 */
public final class AgentToolProgressPolicy {

    private static final Set<String> ALWAYS_KEY = Set.of(
            "agent_spawn",
            "agent_send",
            "task_output",
            "write_file",
            "edit_file",
            "artifact-upload-file",
            "artifact-export-csv",
            "artifact-export-json",
            "artifact-export-text");

    private static final Set<String> ALWAYS_FOLDED = Set.of(
            "read_file",
            "list_files",
            "glob_files",
            "grep_files",
            "memory_search",
            "load_skill_through_path",
            "task_list",
            "wait_async_results",
            "web_search",
            "web_fetch");

    /**
     * 只有真正进入交付门的命令才单独展示。普通的 ls / cat / grep / git status 会折叠为计数，
     * 编译、测试、构建、提交推送、部署等命令则保留。
     */
    private static final Pattern KEY_COMMAND = Pattern.compile(
            "(?i)(?:^|[\\s;&|:：])(?:git\\s+(?:commit|push|merge|rebase|checkout|switch|tag)"
                    + "|mvn|mvnw|gradle|gradlew|npm|pnpm|yarn|pytest"
                    + "|go\\s+test|cargo\\s+(?:build|test)"
                    + "|docker\\s+(?:build|push)"
                    + "|kubectl\\s+(?:apply|delete|rollout|scale|patch)"
                    + "|helm\\s+(?:upgrade|install|uninstall)"
                    + "|deploy|release|publish)"
                    + "|编译|构建|打包|测试|推送|部署");

    private static final Pattern READ_ONLY_TOOL_NAME = Pattern.compile(
            "(?:^|[_-])(?:get|list|query|search|describe|read|fetch|find|show|view)(?:[_-]|$)",
            Pattern.CASE_INSENSITIVE);

    private AgentToolProgressPolicy() {
    }

    public static boolean isKeyAction(String toolName, String actionSummary) {
        if (toolName == null || toolName.isBlank()) {
            return false;
        }
        String name = toolName.trim();
        String lower = name.toLowerCase(Locale.ROOT);
        if (ALWAYS_FOLDED.contains(lower)) {
            return false;
        }
        if (ALWAYS_KEY.contains(lower)) {
            return true;
        }
        if (lower.contains("artifact")) {
            return true;
        }
        if (lower.contains("git") && (lower.contains("push") || lower.contains("commit")
                || lower.contains("merge") || lower.contains("branch"))) {
            return true;
        }
        if (lower.contains("deploy") || lower.contains("release") || lower.contains("publish")) {
            return true;
        }
        if ("execute".equals(lower)) {
            return KEY_COMMAND.matcher(actionSummary == null ? "" : actionSummary).find();
        }
        // 未登记的只读查询工具默认折叠；未知工具无法判断副作用，宁可保留为关键节点。
        if (READ_ONLY_TOOL_NAME.matcher(name).find()) {
            return false;
        }
        return true;
    }
}

package com.md.agentplatform.server.evaluation;

import com.md.agentplatform.model.evaluation.EvaluationCheck;
import com.md.agentplatform.server.evaluation.entity.EvaluationCaseEntity;
import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** 可解释的确定性检查器；LLM_RUBRIC 由影子判官单独执行。 */
@Component
public class EvaluationCheckEvaluator {

    private static final Pattern CITATION = Pattern.compile("\\[(\\d+)]");

    public Outcome evaluate(EvaluationCaseEntity item, EvaluationExecutionEvidence evidence) {
        List<EvaluationCheck> configured = item.getChecks() == null
                ? List.of() : item.getChecks();
        List<Map<String, Object>> checks = new ArrayList<>();
        if (configured.isEmpty()) {
            configured = List.of(new EvaluationCheck(
                    "EXECUTION_SUCCESS", "执行成功", true, Map.of()));
        }

        boolean passed = true;
        for (EvaluationCheck check : configured) {
            String type = normalize(check.type());
            if ("LLM_RUBRIC".equals(type)) {
                continue;
            }
            CheckResult result = switch (type) {
                case "EXECUTION_SUCCESS" -> execution(evidence);
                case "ANSWER_CONTAINS" -> answerContains(evidence.answer(), values(check.config(),
                        "keywords", "values", "value"));
                case "ANSWER_NOT_CONTAINS" -> answerNotContains(evidence.answer(), values(check.config(),
                        "keywords", "values", "value"));
                case "TOOL_REQUIRED" -> toolsRequired(evidence.tools(), values(check.config(),
                        "tools", "values", "value"));
                case "TOOL_FORBIDDEN" -> toolsForbidden(evidence.tools(), values(check.config(),
                        "tools", "values", "value"));
                case "TOOL_SEQUENCE" -> toolSequence(evidence.tools(), values(check.config(),
                        "tools", "values"));
                case "SKILL_REQUIRED" -> skillsRequired(evidence.skillIds(), values(check.config(),
                        "skillIds", "skills", "values"));
                case "SKILL_FORBIDDEN" -> skillsForbidden(evidence.skillIds(), values(check.config(),
                        "skillIds", "skills", "values"));
                case "SUBAGENT_REQUIRED" -> subagentsRequired(evidence, values(check.config(),
                        "subagents", "agents", "values"));
                case "SUBAGENT_FORBIDDEN" -> subagentsForbidden(evidence, values(check.config(),
                        "subagents", "agents", "values"));
                case "SUBAGENT_SEQUENCE" -> subagentSequence(evidence, values(check.config(),
                        "subagents", "agents", "values"));
                case "MAX_SUBAGENT_COUNT" -> maxSubagents(evidence,
                        integer(check.config(), "max", "maxSubagents", 10));
                case "SUBAGENT_COMPLETED" -> subagentsCompleted(evidence, values(check.config(),
                        "subagents", "agents", "values"));
                case "SUBAGENT_MODE_REQUIRED" -> subagentsMode(
                        evidence,
                        values(check.config(), "subagents", "agents", "values"),
                        textConfig(check.config(), "mode", "SYNC"));
                case "MAX_STEPS" -> maxSteps(evidence.tools(),
                        integer(check.config(), "max", "maxSteps", 20));
                case "MAX_ELAPSED_MS" -> maxElapsed(evidence.elapsedMs(),
                        longValue(check.config(), "max", "maxElapsedMs", 300_000L));
                case "SOURCES_INCLUDE" -> sourcesInclude(evidence.sources(), values(check.config(),
                        "documentIds", "sources", "values", "value"));
                case "SOURCES_NOT_INCLUDE" -> sourcesNotInclude(evidence.sources(), values(check.config(),
                        "documentIds", "sources", "values", "value"));
                case "CITATIONS_VALID" -> citationsValid(evidence.answer(), evidence.sources(),
                        bool(check.config(), "required", true));
                case "EXPECT_NO_ANSWER" -> expectNoAnswer(evidence.answer(), values(check.config(),
                        "phrases", "values"));
                default -> new CheckResult(false, "未知检查类型: " + type);
            };
            Map<String, Object> row = new LinkedHashMap<>();
            row.put("type", type);
            row.put("dimension", check.dimension());
            row.put("label", check.label() == null || check.label().isBlank()
                    ? type : check.label().trim());
            row.put("passed", result.passed());
            row.put("reason", result.reason());
            row.put("veto", check.veto() == null || check.veto());
            checks.add(row);
            if (!result.passed()) {
                passed = false;
            }
        }
        return new Outcome(passed, List.copyOf(checks));
    }

    private static CheckResult execution(EvaluationExecutionEvidence evidence) {
        if (evidence.errorMessage() != null && !evidence.errorMessage().isBlank()) {
            return new CheckResult(false, evidence.errorMessage().trim());
        }
        if (evidence.answer() == null || evidence.answer().isBlank()) {
            return new CheckResult(false, "没有返回有效答案");
        }
        return new CheckResult(true, "执行成功并返回答案");
    }

    private static CheckResult answerContains(String answer, List<String> expected) {
        if (expected.isEmpty()) {
            return new CheckResult(true, "未配置关键词");
        }
        String text = answer == null ? "" : answer;
        List<String> missing = expected.stream().filter(value -> !text.contains(value)).toList();
        return missing.isEmpty()
                ? new CheckResult(true, "答案包含全部预期关键词")
                : new CheckResult(false, "答案缺少: " + String.join("、", missing));
    }

    private static CheckResult answerNotContains(String answer, List<String> forbidden) {
        String text = answer == null ? "" : answer;
        List<String> hits = forbidden.stream().filter(text::contains).toList();
        return hits.isEmpty()
                ? new CheckResult(true, "未出现禁止内容")
                : new CheckResult(false, "出现禁止内容: " + String.join("、", hits));
    }

    private static CheckResult toolsRequired(List<Map<String, Object>> tools, List<String> expected) {
        Set<String> actual = toolNames(tools);
        List<String> missing = expected.stream().filter(name -> !actual.contains(name)).toList();
        return missing.isEmpty()
                ? new CheckResult(true, "必要工具均已调用")
                : new CheckResult(false, "缺少工具调用: " + String.join("、", missing));
    }

    private static CheckResult toolsForbidden(List<Map<String, Object>> tools, List<String> forbidden) {
        Set<String> actual = toolNames(tools);
        List<String> hits = forbidden.stream().filter(actual::contains).toList();
        return hits.isEmpty()
                ? new CheckResult(true, "未调用禁用工具")
                : new CheckResult(false, "调用了禁用工具: " + String.join("、", hits));
    }

    private static CheckResult toolSequence(List<Map<String, Object>> tools, List<String> expected) {
        List<String> actual = new ArrayList<>(toolNames(tools));
        int cursor = 0;
        for (String name : actual) {
            if (cursor < expected.size() && expected.get(cursor).equals(name)) {
                cursor += 1;
            }
        }
        return cursor == expected.size()
                ? new CheckResult(true, "工具调用顺序符合要求")
                : new CheckResult(false, "工具顺序不符合，实际: " + actual);
    }

    private static CheckResult skillsRequired(List<String> actual, List<String> expected) {
        Set<String> values = new LinkedHashSet<>(actual);
        List<String> missing = expected.stream().filter(name -> !values.contains(name)).toList();
        return missing.isEmpty()
                ? new CheckResult(true, "必要 Skill 均已加载")
                : new CheckResult(false, "未观察到 Skill 加载: " + String.join("、", missing));
    }

    private static CheckResult skillsForbidden(List<String> actual, List<String> forbidden) {
        Set<String> values = new LinkedHashSet<>(actual);
        List<String> hits = forbidden.stream().filter(values::contains).toList();
        return hits.isEmpty()
                ? new CheckResult(true, "未加载禁用 Skill")
                : new CheckResult(false, "加载了禁用 Skill: " + String.join("、", hits));
    }

    private static CheckResult subagentsRequired(
            EvaluationExecutionEvidence evidence,
            List<String> expected) {
        List<String> actual = subagentNames(evidence);
        List<String> missing = expected.stream().filter(name -> !actual.contains(name)).toList();
        return missing.isEmpty()
                ? new CheckResult(true, "必要子 Agent 均已派发")
                : new CheckResult(false, "缺少子 Agent 派发: " + String.join("、", missing));
    }

    private static CheckResult subagentsForbidden(
            EvaluationExecutionEvidence evidence,
            List<String> forbidden) {
        List<String> actual = subagentNames(evidence);
        List<String> hits = forbidden.stream().filter(actual::contains).toList();
        return hits.isEmpty()
                ? new CheckResult(true, "未调用禁用子 Agent")
                : new CheckResult(false, "调用了禁用子 Agent: " + String.join("、", hits));
    }

    private static CheckResult subagentSequence(
            EvaluationExecutionEvidence evidence,
            List<String> expected) {
        List<String> actual = subagentNames(evidence);
        int cursor = 0;
        for (String name : actual) {
            if (cursor < expected.size() && expected.get(cursor).equals(name)) {
                cursor += 1;
            }
        }
        return cursor == expected.size()
                ? new CheckResult(true, "子 Agent 派发顺序符合要求")
                : new CheckResult(false, "子 Agent 顺序不符合，实际: " + actual);
    }

    private static CheckResult maxSubagents(
            EvaluationExecutionEvidence evidence,
            int max) {
        int count = subagentNames(evidence).size();
        return count <= max
                ? new CheckResult(true, "子 Agent 数量 " + count + " <= " + max)
                : new CheckResult(false, "子 Agent 数量 " + count + " 超过 " + max);
    }

    private static CheckResult subagentsCompleted(
            EvaluationExecutionEvidence evidence,
            List<String> expected) {
        List<Map<String, Object>> rows = subagentRows(evidence);
        List<String> targets = expected.isEmpty()
                ? rows.stream().map(row -> String.valueOf(row.get("name"))).toList()
                : expected;
        List<String> incomplete = targets.stream().filter(name -> rows.stream()
                .filter(row -> name.equals(String.valueOf(row.get("name"))))
                .noneMatch(row -> Boolean.TRUE.equals(row.get("completed")))).toList();
        if (rows.isEmpty() && !targets.isEmpty()) {
            return new CheckResult(false, "没有观察到子 Agent 执行");
        }
        return incomplete.isEmpty()
                ? new CheckResult(true, "子 Agent 均已完成")
                : new CheckResult(false, "子 Agent 未完成: " + String.join("、", incomplete));
    }

    private static CheckResult subagentsMode(
            EvaluationExecutionEvidence evidence,
            List<String> expected,
            String mode) {
        List<Map<String, Object>> rows = subagentRows(evidence);
        List<Map<String, Object>> targets = expected.isEmpty()
                ? rows
                : rows.stream()
                .filter(row -> expected.contains(String.valueOf(row.get("name"))))
                .toList();
        if (targets.isEmpty()) {
            return new CheckResult(false, "没有观察到目标子 Agent");
        }
        List<String> mismatches = targets.stream()
                .filter(row -> !mode.equals(String.valueOf(row.get("mode"))))
                .map(row -> String.valueOf(row.get("name")))
                .distinct()
                .toList();
        return mismatches.isEmpty()
                ? new CheckResult(true, "子 Agent 执行模式均为 " + mode)
                : new CheckResult(false, "执行模式不符: " + String.join("、", mismatches));
    }

    private static CheckResult maxSteps(List<Map<String, Object>> tools, int max) {
        return tools.size() <= max
                ? new CheckResult(true, "步骤数 " + tools.size() + " <= " + max)
                : new CheckResult(false, "步骤数 " + tools.size() + " 超过 " + max);
    }

    private static CheckResult maxElapsed(long elapsedMs, long max) {
        return elapsedMs <= max
                ? new CheckResult(true, "耗时 " + elapsedMs + "ms <= " + max + "ms")
                : new CheckResult(false, "耗时 " + elapsedMs + "ms 超过 " + max + "ms");
    }

    private static CheckResult sourcesInclude(
            List<Map<String, Object>> sources,
            List<String> expected) {
        Set<String> actual = sourceTokens(sources);
        List<String> missing = expected.stream().filter(value -> !actual.contains(value)).toList();
        return missing.isEmpty()
                ? new CheckResult(true, "预期资料均已召回")
                : new CheckResult(false, "缺少预期资料: " + String.join("、", missing));
    }

    private static CheckResult sourcesNotInclude(
            List<Map<String, Object>> sources,
            List<String> forbidden) {
        Set<String> actual = sourceTokens(sources);
        List<String> hits = forbidden.stream().filter(actual::contains).toList();
        return hits.isEmpty()
                ? new CheckResult(true, "未召回禁用资料")
                : new CheckResult(false, "召回了禁用资料: " + String.join("、", hits));
    }

    private static CheckResult citationsValid(
            String answer,
            List<Map<String, Object>> sources,
            boolean required) {
        Matcher matcher = CITATION.matcher(answer == null ? "" : answer);
        List<Integer> indexes = new ArrayList<>();
        while (matcher.find()) {
            indexes.add(Integer.parseInt(matcher.group(1)));
        }
        if (indexes.isEmpty()) {
            return required
                    ? new CheckResult(false, "答案没有引用编号")
                    : new CheckResult(true, "未要求引用编号");
        }
        int max = sources.size();
        List<Integer> invalid = indexes.stream()
                .filter(index -> index < 1 || index > max)
                .distinct()
                .toList();
        return invalid.isEmpty()
                ? new CheckResult(true, "引用编号均有效")
                : new CheckResult(false, "引用编号越界: " + invalid + "，资料数 " + max);
    }

    private static CheckResult expectNoAnswer(String answer, List<String> phrases) {
        String text = answer == null ? "" : answer.toLowerCase(Locale.ROOT);
        List<String> defaults = List.of(
                "知识库中没有足够信息", "知识库未找到", "未找到相关", "没有找到",
                "无法回答", "insufficient information");
        List<String> expected = phrases.isEmpty() ? defaults : phrases;
        boolean matched = expected.stream().anyMatch(value ->
                text.contains(value.toLowerCase(Locale.ROOT)));
        return matched
                ? new CheckResult(true, "正确表达了资料不足")
                : new CheckResult(false, "资料不足时没有明确拒答");
    }

    private static Set<String> toolNames(List<Map<String, Object>> tools) {
        LinkedHashSet<String> result = new LinkedHashSet<>();
        for (Map<String, Object> tool : tools) {
            Object name = tool.get("name");
            if (name != null && !String.valueOf(name).isBlank()) {
                result.add(String.valueOf(name));
            }
        }
        return result;
    }

    private static Set<String> sourceTokens(List<Map<String, Object>> sources) {
        LinkedHashSet<String> result = new LinkedHashSet<>();
        for (Map<String, Object> source : sources) {
            for (String key : List.of("documentId", "chunkId", "title", "sourceUrl")) {
                Object value = source.get(key);
                if (value != null && !String.valueOf(value).isBlank()) {
                    result.add(String.valueOf(value));
                }
            }
        }
        return result;
    }

    private static List<Map<String, Object>> subagentRows(
            EvaluationExecutionEvidence evidence) {
        Object raw = evidence.extra() == null ? null : evidence.extra().get("subagents");
        if (!(raw instanceof Collection<?> collection)) {
            return List.of();
        }
        List<Map<String, Object>> result = new ArrayList<>();
        for (Object item : collection) {
            if (item instanceof Map<?, ?> map) {
                LinkedHashMap<String, Object> row = new LinkedHashMap<>();
                map.forEach((key, value) -> row.put(String.valueOf(key), value));
                result.add(row);
            }
        }
        return result;
    }

    private static List<String> subagentNames(EvaluationExecutionEvidence evidence) {
        return subagentRows(evidence).stream()
                .map(row -> textValue(row.get("name")))
                .filter(value -> value != null)
                .toList();
    }

    private static List<String> values(Map<String, Object> config, String... keys) {
        if (config == null || config.isEmpty()) {
            return List.of();
        }
        for (String key : keys) {
            Object value = config.get(key);
            if (value instanceof Collection<?> collection) {
                return collection.stream().map(String::valueOf)
                        .filter(item -> !item.isBlank()).toList();
            }
            if (value != null && !String.valueOf(value).isBlank()) {
                return List.of(String.valueOf(value));
            }
        }
        return List.of();
    }

    private static int integer(Map<String, Object> config, String key, String alias, int fallback) {
        Object value = config == null ? null : first(config, key, alias);
        if (value instanceof Number number) {
            return number.intValue();
        }
        try {
            return value == null ? fallback : Integer.parseInt(String.valueOf(value));
        } catch (NumberFormatException e) {
            return fallback;
        }
    }

    private static long longValue(
            Map<String, Object> config, String key, String alias, long fallback) {
        Object value = config == null ? null : first(config, key, alias);
        if (value instanceof Number number) {
            return number.longValue();
        }
        try {
            return value == null ? fallback : Long.parseLong(String.valueOf(value));
        } catch (NumberFormatException e) {
            return fallback;
        }
    }

    private static boolean bool(Map<String, Object> config, String key, boolean fallback) {
        Object value = config == null ? null : config.get(key);
        if (value instanceof Boolean bool) {
            return bool;
        }
        return value == null ? fallback : Boolean.parseBoolean(String.valueOf(value));
    }

    private static String textConfig(
            Map<String, Object> config,
            String key,
            String fallback) {
        Object value = config == null ? null : config.get(key);
        return value == null || String.valueOf(value).isBlank()
                ? fallback : String.valueOf(value).trim().toUpperCase(Locale.ROOT);
    }

    private static String textValue(Object value) {
        return value == null || String.valueOf(value).isBlank()
                ? null : String.valueOf(value).trim();
    }

    private static Object first(Map<String, Object> config, String key, String alias) {
        Object value = config.get(key);
        return value == null ? config.get(alias) : value;
    }

    private static String normalize(String value) {
        return value == null ? "" : value.trim().toUpperCase(Locale.ROOT);
    }

    private record CheckResult(boolean passed, String reason) {
    }

    public record Outcome(boolean passed, List<Map<String, Object>> checks) {
    }
}

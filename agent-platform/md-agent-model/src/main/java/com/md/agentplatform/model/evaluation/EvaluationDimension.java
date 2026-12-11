package com.md.agentplatform.model.evaluation;

import java.util.Locale;

/**
 * 评测维度。
 *
 * <p>Prompt、Tool、Skill 和长任务共用 Agent 执行器；RAG 维度复用统一知识问答入口。
 * 维度只决定 Case 的目标类型和统计归类，不单独复制执行链路。
 */
public enum EvaluationDimension {
    PROMPT,
    TOOL,
    SKILL,
    LONG_TASK,
    RAG_MODEL,
    RAG_AGENT,
    RAG_AGENTIC;

    public static EvaluationDimension parse(String raw) {
        if (raw == null || raw.isBlank()) {
            throw new IllegalArgumentException("评测维度不能为空");
        }
        try {
            return valueOf(raw.trim().toUpperCase(Locale.ROOT));
        } catch (IllegalArgumentException e) {
            throw new IllegalArgumentException(
                    "未知评测维度: " + raw + "，可选值: " + java.util.Arrays.toString(values()));
        }
    }

    public boolean rag() {
        return this == RAG_MODEL || this == RAG_AGENT || this == RAG_AGENTIC;
    }
}

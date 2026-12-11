package com.md.agentplatform.model.evaluation;

import java.util.List;
import java.util.Locale;

/** 评测运行时可选择的顶层执行目标类型。 */
public enum EvaluationTargetType {
    AGENT,
    HARNESS_AGENT,
    MODEL,
    WORKFLOW,
    RAG;

    public static EvaluationTargetType parse(String raw) {
        if (raw == null || raw.isBlank()) {
            throw new IllegalArgumentException("评测目标类型不能为空");
        }
        try {
            return valueOf(raw.trim().toUpperCase(Locale.ROOT));
        } catch (IllegalArgumentException e) {
            throw new IllegalArgumentException(
                    "未知评测目标类型: " + raw + "，可选值: "
                            + java.util.Arrays.toString(values()));
        }
    }

    public static List<EvaluationTargetType> allowedFor(EvaluationDimension dimension) {
        if (dimension == EvaluationDimension.RAG_MODEL
                || dimension == EvaluationDimension.RAG_AGENT
                || dimension == EvaluationDimension.RAG_AGENTIC) {
            return List.of(RAG);
        }
        return List.of(AGENT, HARNESS_AGENT, WORKFLOW);
    }
}

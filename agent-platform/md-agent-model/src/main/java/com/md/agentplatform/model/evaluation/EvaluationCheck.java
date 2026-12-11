package com.md.agentplatform.model.evaluation;

import java.util.Map;

/**
 * 一条可解释的评测检查。
 *
 * @param type   检查类型，例如 TOOL_REQUIRED、ANSWER_CONTAINS、SOURCES_INCLUDE
 * @param dimension 该规则归属的评测维度
 * @param label  页面展示名称；为空时使用 type
 * @param veto   是否硬门槛；当前所有检查都参与最终通过判断，保留该字段供后续分级
 * @param config 检查参数
 */
public record EvaluationCheck(
        String type,
        String dimension,
        String label,
        Boolean veto,
        Map<String, Object> config) {

    public EvaluationCheck(
            String type,
            String label,
            Boolean veto,
            Map<String, Object> config) {
        this(type, null, label, veto, config);
    }
}

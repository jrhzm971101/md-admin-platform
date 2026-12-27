package com.md.agentplatform.model.evaluation;

import java.util.List;
import java.util.Map;

/** 评测模块的写请求。 */
public final class EvaluationRequests {

    private EvaluationRequests() {
    }

    /**
     * 新增或修改 Case。
     *
     * <p>{@code input/target/expected} 保持 JSON 结构，便于不同维度复用同一张表。
     * {@code target} 可由 Run 级目标覆盖，例如同一批题切换 Prompt/Agent 版本。
     */
    public record CaseUpsert(
            String caseKey,
            String name,
            List<String> dimensions,
            Map<String, Object> input,
            Map<String, Object> target,
            Map<String, Object> expected,
            List<EvaluationCheck> checks,
            List<String> tags,
            Boolean enabled) {
    }

    /**
     * 启动一次评测。
     *
     * @param target         Run 级目标，覆盖 Case.target 中同名字段
     * @param judgeModelRef  配置后对带 LLM_RUBRIC 检查的 Case 做影子评判
     * @param baselineRunId  可选基线，用于结果页直接展示变化
     */
    public record RunCreate(
            String name,
            List<String> caseIds,
            Map<String, Object> target,
            String judgeModelRef,
            String baselineRunId,
            String suiteId) {
    }

    /** 新增或修改一个可复用的评测集。 */
    public record SuiteUpsert(
            String suiteKey,
            String name,
            String description,
            List<String> caseIds,
            Boolean enabled) {
    }

    /** 评测集包内的一条评测集定义，用 caseKey 引用同一文件中的案例。 */
    public record SuiteImport(
            String suiteKey,
            String name,
            String description,
            List<String> caseKeys,
            Boolean enabled) {
    }

    /** 一次性导入多个案例及其评测集；稳定 Key 已存在时更新。 */
    public record BundleImport(
            List<CaseUpsert> cases,
            List<SuiteImport> suites) {
    }
}

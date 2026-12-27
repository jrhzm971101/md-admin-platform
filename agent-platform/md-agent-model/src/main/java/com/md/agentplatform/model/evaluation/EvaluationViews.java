package com.md.agentplatform.model.evaluation;

import java.util.List;
import java.util.Map;

/** 评测 API 的只读视图。 */
public final class EvaluationViews {

    private EvaluationViews() {
    }

    public record CaseView(
            String caseId,
            String caseKey,
            String name,
            List<String> dimensions,
            Map<String, Object> input,
            Map<String, Object> target,
            Map<String, Object> expected,
            List<EvaluationCheck> checks,
            List<String> tags,
            boolean enabled,
            long createdAtMs,
            long updatedAtMs) {
    }

    public record RunView(
            String evalRunId,
            String name,
            String status,
            int totalCases,
            int passedCases,
            int failedCases,
            double passRate,
            long averageElapsedMs,
            long p95ElapsedMs,
            long inputTokens,
            long outputTokens,
            Map<String, Object> target,
            String judgeModelRef,
            String baselineRunId,
            long startedAtMs,
            Long endedAtMs,
            String errorMessage,
            String createdBy) {
    }

    public record ResultView(
            long id,
            String evalRunId,
            String caseId,
            String caseKey,
            String caseName,
            String dimension,
            List<String> dimensions,
            String status,
            boolean passed,
            String traceRunId,
            String ragQueryId,
            String answer,
            Map<String, Object> evidence,
            List<Map<String, Object>> checks,
            Map<String, Object> judge,
            long elapsedMs,
            long retrievalElapsedMs,
            long generationElapsedMs,
            int inputTokens,
            int outputTokens,
            String errorMessage,
            long createdAtMs) {
    }

    public record DimensionStat(
            String dimension,
            int total,
            int passed,
            double passRate,
            long averageElapsedMs,
            long inputTokens,
            long outputTokens) {
    }

    public record RunDetail(
            RunView run,
            List<DimensionStat> dimensions,
            List<ResultView> results) {
    }

    public record DimensionDelta(
            String dimension,
            double baselinePassRate,
            double candidatePassRate,
            double passRateDelta,
            long elapsedMsDelta,
            long inputTokensDelta,
            long outputTokensDelta) {
    }

    public record Comparison(
            RunView baseline,
            RunView candidate,
            double passRateDelta,
            long elapsedMsDelta,
            long inputTokensDelta,
            long outputTokensDelta,
            List<DimensionDelta> dimensions) {
    }

    public record SuiteView(
            String suiteId,
            String suiteKey,
            String name,
            String description,
            int version,
            boolean enabled,
            List<String> caseIds,
            long createdAtMs,
            long updatedAtMs,
            String createdBy,
            String updatedBy) {
    }

    public record ImportSummary(
            int caseCount,
            int suiteCount,
            int createdCases,
            int updatedCases,
            int createdSuites,
            int updatedSuites,
            List<String> caseIds,
            List<String> suiteIds) {
    }
}

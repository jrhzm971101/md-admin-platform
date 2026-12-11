package com.md.agentplatform.server.evaluation;

import java.util.List;
import java.util.Map;

/** Runner 从 Agent/RAG 执行链路收集出的统一证据。 */
public record EvaluationExecutionEvidence(
        String answer,
        String traceRunId,
        String ragQueryId,
        List<Map<String, Object>> tools,
        List<String> skillIds,
        List<Map<String, Object>> sources,
        long elapsedMs,
        long retrievalElapsedMs,
        long generationElapsedMs,
        int inputTokens,
        int outputTokens,
        String errorMessage,
        Map<String, Object> extra) {
}

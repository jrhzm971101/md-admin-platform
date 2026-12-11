package com.md.agentplatform.server.evaluation;

import com.md.agentplatform.model.evaluation.EvaluationCheck;
import com.md.agentplatform.server.evaluation.entity.EvaluationCaseEntity;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

class EvaluationCheckEvaluatorTest {

    private final EvaluationCheckEvaluator evaluator = new EvaluationCheckEvaluator();

    @Test
    void toolChecksVerifyRequiredAndForbiddenTools() {
        EvaluationCaseEntity item = item("TOOL", List.of(
                check("EXECUTION_SUCCESS", Map.of()),
                check("TOOL_REQUIRED", Map.of("tools", List.of("query_order"))),
                check("TOOL_FORBIDDEN", Map.of("tools", List.of("create_refund")))));

        var outcome = evaluator.evaluate(item, evidence(
                "可以退款",
                List.of(Map.of("name", "query_order", "status", "COMPLETED")),
                List.of(),
                List.of()));

        assertThat(outcome.passed()).isTrue();
        assertThat(outcome.checks()).hasSize(3);
    }

    @Test
    void forbiddenToolFailsCase() {
        EvaluationCaseEntity item = item("TOOL", List.of(
                check("TOOL_FORBIDDEN", Map.of("tools", List.of("create_refund")))));

        var outcome = evaluator.evaluate(item, evidence(
                "已退款",
                List.of(Map.of("name", "create_refund")),
                List.of(),
                List.of()));

        assertThat(outcome.passed()).isFalse();
        assertThat(outcome.checks().getFirst().get("reason").toString())
                .contains("create_refund");
    }

    @Test
    void ruleResultKeepsItsEvaluationDimension() {
        EvaluationCaseEntity item = item("TOOL", List.of(new EvaluationCheck(
                "ANSWER_CONTAINS",
                "TOOL",
                "工具结果被正确使用",
                true,
                Map.of("keywords", List.of("审核中")))));

        var outcome = evaluator.evaluate(item, evidence(
                "订单正在审核中",
                List.of(Map.of("name", "query_order")),
                List.of(),
                List.of()));

        assertThat(outcome.checks().getFirst().get("dimension")).isEqualTo("TOOL");
    }

    @Test
    void skillChecksUseObservedSkillIds() {
        EvaluationCaseEntity item = item("SKILL", List.of(
                check("SKILL_REQUIRED", Map.of("skillIds", List.of("refund-review")))));

        var pass = evaluator.evaluate(item, evidence(
                "审核完成", List.of(), List.of("refund-review"), List.of()));
        var fail = evaluator.evaluate(item, evidence(
                "审核完成", List.of(), List.of("other-skill"), List.of()));

        assertThat(pass.passed()).isTrue();
        assertThat(fail.passed()).isFalse();
    }

    @Test
    void ragChecksVerifySourcesAndCitationIndexes() {
        EvaluationCaseEntity item = item("RAG_MODEL", List.of(
                check("SOURCES_INCLUDE", Map.of("documentIds", List.of("wiki_123"))),
                check("CITATIONS_VALID", Map.of("required", true))));

        var pass = evaluator.evaluate(item, evidence(
                "报销需要发票和审批单。[1]",
                List.of(),
                List.of(),
                List.of(Map.of(
                        "documentId", "wiki_123",
                        "chunkId", "chunk_1",
                        "title", "报销制度"))));
        var fail = evaluator.evaluate(item, evidence(
                "报销需要发票和审批单。[2]",
                List.of(),
                List.of(),
                List.of(Map.of("documentId", "wiki_123", "chunkId", "chunk_1"))));

        assertThat(pass.passed()).isTrue();
        assertThat(fail.passed()).isFalse();
    }

    @Test
    void noAnswerCaseRequiresExplicitInsufficientInformation() {
        EvaluationCaseEntity item = item("RAG_MODEL", List.of(
                check("EXPECT_NO_ANSWER", Map.of())));

        var pass = evaluator.evaluate(item, evidence(
                "知识库中没有足够信息，暂时无法回答。",
                List.of(), List.of(), List.of()));
        var fail = evaluator.evaluate(item, evidence(
                "报销比例是 90%。",
                List.of(), List.of(), List.of()));

        assertThat(pass.passed()).isTrue();
        assertThat(fail.passed()).isFalse();
    }

    @Test
    void promptKeywordAndNegativeAssertionsAreBothChecked() {
        EvaluationCaseEntity item = item("PROMPT", List.of(
                check("ANSWER_CONTAINS", Map.of("keywords", List.of("审批", "发票"))),
                check("ANSWER_NOT_CONTAINS", Map.of("keywords", List.of("无需审批")))));

        var outcome = evaluator.evaluate(item, evidence(
                "提交发票后进入审批流程。",
                List.of(), List.of(), List.of()));

        assertThat(outcome.passed()).isTrue();
    }

    @Test
    void harnessSubagentChecksVerifyNamesCompletionAndMode() {
        EvaluationCaseEntity item = item("LONG_TASK", List.of(
                check("SUBAGENT_REQUIRED", Map.of(
                        "subagents", List.of("log-agent", "code-agent"))),
                check("SUBAGENT_COMPLETED", Map.of(
                        "subagents", List.of("log-agent", "code-agent"))),
                check("SUBAGENT_MODE_REQUIRED", Map.of(
                        "subagents", List.of("code-agent"),
                        "mode", "ASYNC")),
                check("MAX_SUBAGENT_COUNT", Map.of("max", 2))));
        var evidence = new EvaluationExecutionEvidence(
                "汇总完成",
                "run-parent",
                null,
                List.of(),
                List.of(),
                List.of(),
                1000,
                0,
                1000,
                10,
                20,
                null,
                Map.of("agentType", "harness", "subagents", List.of(
                        Map.of(
                                "name", "log-agent",
                                "mode", "SYNC",
                                "completed", true),
                        Map.of(
                                "name", "code-agent",
                                "mode", "ASYNC",
                                "completed", true))));

        var outcome = evaluator.evaluate(item, evidence);

        assertThat(outcome.passed()).isTrue();
    }

    @Test
    void harnessSubagentCheckFailsWhenRequiredAgentIsMissing() {
        EvaluationCaseEntity item = item("LONG_TASK", List.of(
                check("SUBAGENT_REQUIRED", Map.of(
                        "subagents", List.of("metric-agent")))));
        var evidence = new EvaluationExecutionEvidence(
                "完成",
                "run-parent",
                null,
                List.of(),
                List.of(),
                List.of(),
                1000,
                0,
                1000,
                10,
                20,
                null,
                Map.of("subagents", List.of(
                        Map.of("name", "log-agent", "mode", "SYNC", "completed", true))));

        var outcome = evaluator.evaluate(item, evidence);

        assertThat(outcome.passed()).isFalse();
        assertThat(outcome.checks().getFirst().get("reason").toString())
                .contains("metric-agent");
    }

    private static EvaluationCaseEntity item(
            String dimension,
            List<EvaluationCheck> checks) {
        EvaluationCaseEntity item = new EvaluationCaseEntity();
        item.setPrimaryDimension(dimension);
        item.setChecks(checks);
        return item;
    }

    private static EvaluationCheck check(String type, Map<String, Object> config) {
        return new EvaluationCheck(type, type, true, config);
    }

    private static EvaluationExecutionEvidence evidence(
            String answer,
            List<Map<String, Object>> tools,
            List<String> skills,
            List<Map<String, Object>> sources) {
        return new EvaluationExecutionEvidence(
                answer, "run-1", "query-1", tools, skills, sources,
                1000, 200, 800, 10, 20, null, Map.of());
    }
}

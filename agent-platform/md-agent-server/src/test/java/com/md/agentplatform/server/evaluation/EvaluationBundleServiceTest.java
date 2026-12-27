package com.md.agentplatform.server.evaluation;

import com.md.agentplatform.model.evaluation.EvaluationRequests;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class EvaluationBundleServiceTest {

    private final EvaluationSchemaStore schema = mock(EvaluationSchemaStore.class);
    private final EvaluationCaseService cases = mock(EvaluationCaseService.class);
    private final EvaluationSuiteService suites = mock(EvaluationSuiteService.class);
    private final EvaluationBundleService service =
            new EvaluationBundleService(schema, cases, suites);

    @Test
    void importMapsCaseKeysAndCountsCreatedAndUpdatedResources() {
        var first = caseItem("regression-p1");
        var second = caseItem("regression-p2");
        var suite = new EvaluationRequests.SuiteImport(
                "prompt-regression",
                "Prompt 回归集",
                null,
                List.of("regression-p1", "regression-p2"),
                true);
        when(cases.importOrUpdate(first))
                .thenReturn(new EvaluationCaseService.ImportOutcome("ec-1", true));
        when(cases.importOrUpdate(second))
                .thenReturn(new EvaluationCaseService.ImportOutcome("ec-2", false));
        when(suites.importFromPackage(
                eq(suite),
                eq(Map.of("regression-p1", "ec-1", "regression-p2", "ec-2")),
                eq("tester")))
                .thenReturn(new EvaluationSuiteService.ImportOutcome("es-1", true));

        var result = service.importPackage(
                new EvaluationRequests.BundleImport(List.of(first, second), List.of(suite)),
                "tester");

        assertThat(result.caseCount()).isEqualTo(2);
        assertThat(result.createdCases()).isEqualTo(1);
        assertThat(result.updatedCases()).isEqualTo(1);
        assertThat(result.suiteCount()).isEqualTo(1);
        assertThat(result.createdSuites()).isEqualTo(1);
        assertThat(result.caseIds()).containsExactly("ec-1", "ec-2");
        assertThat(result.suiteIds()).containsExactly("es-1");
        verify(schema).ensureSchema();
    }

    @Test
    void duplicateStableKeysAreRejectedBeforeWriting() {
        var bundle = new EvaluationRequests.BundleImport(
                List.of(caseItem("duplicate"), caseItem("duplicate")),
                List.of());

        assertThatThrownBy(() -> service.importPackage(bundle, "tester"))
                .isInstanceOf(org.springframework.web.server.ResponseStatusException.class)
                .hasMessageContaining("重复的 caseKey");
        verify(cases, never()).importOrUpdate(org.mockito.ArgumentMatchers.any());
    }

    private static EvaluationRequests.CaseUpsert caseItem(String key) {
        return new EvaluationRequests.CaseUpsert(
                key,
                key,
                List.of("PROMPT"),
                Map.of("message", "问题"),
                Map.of("type", "AGENT", "agentId", "ops_assistant"),
                Map.of(),
                List.of(),
                List.of(),
                true);
    }
}

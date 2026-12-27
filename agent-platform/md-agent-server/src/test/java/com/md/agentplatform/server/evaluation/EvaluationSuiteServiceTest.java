package com.md.agentplatform.server.evaluation;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.md.agentplatform.model.evaluation.EvaluationCheck;
import com.md.agentplatform.model.evaluation.EvaluationRequests;
import com.md.agentplatform.server.evaluation.entity.EvaluationCaseEntity;
import com.md.agentplatform.server.evaluation.entity.EvaluationRunEntity;
import com.md.agentplatform.server.evaluation.entity.EvaluationSuiteCaseEntity;
import com.md.agentplatform.server.evaluation.entity.EvaluationSuiteEntity;
import com.md.agentplatform.server.evaluation.entity.EvaluationSuiteRunEntity;
import com.md.agentplatform.server.evaluation.mapper.EvaluationSuiteCaseMapper;
import com.md.agentplatform.server.evaluation.mapper.EvaluationSuiteMapper;
import com.md.agentplatform.server.evaluation.mapper.EvaluationSuiteRunMapper;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.web.server.ResponseStatusException;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class EvaluationSuiteServiceTest {

    private final EvaluationSuiteMapper suiteMapper = mock(EvaluationSuiteMapper.class);
    private final EvaluationSuiteCaseMapper memberMapper = mock(EvaluationSuiteCaseMapper.class);
    private final EvaluationSuiteRunMapper suiteRunMapper = mock(EvaluationSuiteRunMapper.class);
    private final EvaluationCaseService caseService = mock(EvaluationCaseService.class);
    private final EvaluationSchemaStore schema = mock(EvaluationSchemaStore.class);
    private final ObjectMapper objectMapper = new ObjectMapper();
    private final List<EvaluationSuiteCaseEntity> savedMembers = new ArrayList<>();

    private final EvaluationSuiteService service = new EvaluationSuiteService(
            suiteMapper,
            memberMapper,
            suiteRunMapper,
            caseService,
            schema,
            objectMapper);

    @BeforeEach
    void setUpMembers() {
        savedMembers.clear();
        when(memberMapper.insert(any(EvaluationSuiteCaseEntity.class))).thenAnswer(invocation -> {
            savedMembers.add(invocation.getArgument(0));
            return 1;
        });
        when(memberMapper.selectList(any())).thenAnswer(invocation -> savedMembers.stream()
                .sorted(java.util.Comparator.comparing(EvaluationSuiteCaseEntity::getSortOrder))
                .toList());
    }

    @Test
    void createKeepsMemberOrderAndDeduplicatesCases() {
        EvaluationCaseEntity first = testCase("c1", true);
        EvaluationCaseEntity second = testCase("c2", true);
        when(caseService.entities(anyList())).thenAnswer(invocation -> {
            @SuppressWarnings("unchecked")
            List<String> ids = invocation.getArgument(0);
            return ids.stream()
                    .map(id -> "c1".equals(id) ? first : second)
                    .toList();
        });

        var view = service.create(
                new EvaluationRequests.SuiteUpsert(
                        "regression",
                        "回归评测集",
                        "核心链路",
                        List.of("c2", "c1", "c2"),
                        true),
                "tester");

        assertThat(view.version()).isEqualTo(1);
        assertThat(view.caseIds()).containsExactly("c2", "c1");
        assertThat(savedMembers).extracting(EvaluationSuiteCaseEntity::getCaseId)
                .containsExactly("c2", "c1");
        assertThat(savedMembers).extracting(EvaluationSuiteCaseEntity::getSortOrder)
                .containsExactly(0, 1);
        var inserted = ArgumentCaptor.forClass(EvaluationSuiteEntity.class);
        verify(suiteMapper).insert(inserted.capture());
        assertThat(inserted.getValue().getCreatedBy()).isEqualTo("tester");
        assertThat(inserted.getValue().getUpdatedBy()).isEqualTo("tester");
    }

    @Test
    void updateIncrementsVersion() {
        EvaluationSuiteEntity existing = new EvaluationSuiteEntity();
        existing.setSuiteId("es-1");
        existing.setSuiteKey("regression");
        existing.setName("旧名称");
        existing.setVersion(2);
        existing.setEnabled(true);
        when(suiteMapper.selectById("es-1")).thenReturn(existing);
        when(caseService.entities(anyList())).thenReturn(List.of(testCase("c1", true)));

        var view = service.update(
                "es-1",
                new EvaluationRequests.SuiteUpsert(
                        "regression",
                        "新名称",
                        null,
                        List.of("c1"),
                        true),
                "editor");

        assertThat(view.version()).isEqualTo(3);
        assertThat(view.name()).isEqualTo("新名称");
        assertThat(view.updatedBy()).isEqualTo("editor");
        verify(suiteMapper).updateById(existing);
    }

    @Test
    void disabledSuiteCannotRun() {
        EvaluationSuiteEntity suite = suite("es-disabled", false);
        when(suiteMapper.selectById("es-disabled")).thenReturn(suite);

        assertThatThrownBy(() -> service.resolveForRun("es-disabled"))
                .isInstanceOf(ResponseStatusException.class)
                .hasMessageContaining("评测集已停用");
    }

    @Test
    void runSkipsDisabledCasesAndKeepsSuiteOrder() {
        when(suiteMapper.selectById("es-1")).thenReturn(suite("es-1", true));
        savedMembers.add(member("es-1", "c2", 0));
        savedMembers.add(member("es-1", "c1", 1));
        when(caseService.entities(List.of("c2", "c1")))
                .thenReturn(List.of(testCase("c2", false), testCase("c1", true)));

        var resolved = service.resolveForRun("es-1");

        assertThat(resolved.cases())
                .extracting(EvaluationCaseEntity::getCaseId)
                .containsExactly("c1");
    }

    @Test
    void runRejectsSuiteWithoutEnabledCases() {
        when(suiteMapper.selectById("es-1")).thenReturn(suite("es-1", true));
        savedMembers.add(member("es-1", "c1", 0));
        when(caseService.entities(List.of("c1")))
                .thenReturn(List.of(testCase("c1", false)));

        assertThatThrownBy(() -> service.resolveForRun("es-1"))
                .isInstanceOf(ResponseStatusException.class)
                .hasMessageContaining("没有启用案例");
    }

    @Test
    void suiteRunExecutesFrozenSnapshotInsteadOfChangedCase() {
        EvaluationCaseEntity original = testCase("c1", true);
        original.setName("快照名称");
        original.setInput(Map.of("message", "原始问题"));
        original.setDimensions(List.of("PROMPT", "TOOL"));
        original.setChecks(List.of(new EvaluationCheck(
                "ANSWER_CONTAINS",
                "PROMPT",
                "包含关键词",
                true,
                Map.of("keyword", "原答案"))));
        EvaluationSuiteRunEntity link = new EvaluationSuiteRunEntity();
        link.setEvalRunId("run-1");
        link.setCasesSnapshot(service.snapshotCases(List.of(original)));
        when(suiteRunMapper.selectOne(any())).thenReturn(link);

        EvaluationRunEntity run = new EvaluationRunEntity();
        run.setEvalRunId("run-1");
        run.setCaseIds(List.of("c1"));
        EvaluationCaseEntity current = testCase("c1", true);
        current.setName("已经修改的名称");
        when(caseService.entities(List.of("c1"))).thenReturn(List.of(current));

        List<EvaluationCaseEntity> restored = service.casesForRun(run);

        assertThat(restored).singleElement().satisfies(item -> {
            assertThat(item.getName()).isEqualTo("快照名称");
            assertThat(item.getInput()).containsEntry("message", "原始问题");
            assertThat(item.getDimensions()).containsExactly("PROMPT", "TOOL");
            assertThat(item.getChecks()).singleElement().satisfies(check ->
                    assertThat(check.config()).containsEntry("keyword", "原答案"));
        });
        verify(caseService, never()).entities(anyList());
    }

    @Test
    void temporaryBatchRunStillReadsCurrentCases() {
        EvaluationRunEntity run = new EvaluationRunEntity();
        run.setEvalRunId("run-temp");
        run.setCaseIds(List.of("c1"));
        when(caseService.entities(List.of("c1"))).thenReturn(List.of(testCase("c1", true)));

        assertThat(service.casesForRun(run))
                .extracting(EvaluationCaseEntity::getCaseId)
                .containsExactly("c1");
    }

    @Test
    void packageImportResolvesCaseKeysAndCreatesOrderedSuite() {
        EvaluationCaseEntity first = testCase("c2", true);
        EvaluationCaseEntity second = testCase("c1", true);
        when(caseService.entities(List.of("c2", "c1")))
                .thenReturn(List.of(first, second));

        var outcome = service.importFromPackage(
                new EvaluationRequests.SuiteImport(
                        "prompt-regression",
                        "Prompt 回归集",
                        "按 caseKey 关联案例",
                        List.of("prompt-1", "prompt-2"),
                        true),
                Map.of("prompt-1", "c2", "prompt-2", "c1"),
                "importer");

        assertThat(outcome.created()).isTrue();
        assertThat(outcome.suiteId()).startsWith("es-");
        assertThat(savedMembers).extracting(EvaluationSuiteCaseEntity::getCaseId)
                .containsExactly("c2", "c1");
    }

    private static EvaluationSuiteEntity suite(String suiteId, boolean enabled) {
        EvaluationSuiteEntity suite = new EvaluationSuiteEntity();
        suite.setSuiteId(suiteId);
        suite.setSuiteKey(suiteId);
        suite.setName("评测集");
        suite.setVersion(1);
        suite.setEnabled(enabled);
        return suite;
    }

    private static EvaluationSuiteCaseEntity member(
            String suiteId, String caseId, int sortOrder) {
        EvaluationSuiteCaseEntity member = new EvaluationSuiteCaseEntity();
        member.setSuiteId(suiteId);
        member.setCaseId(caseId);
        member.setSortOrder(sortOrder);
        return member;
    }

    private static EvaluationCaseEntity testCase(String caseId, boolean enabled) {
        EvaluationCaseEntity item = new EvaluationCaseEntity();
        item.setCaseId(caseId);
        item.setCaseKey(caseId);
        item.setName(caseId);
        item.setPrimaryDimension("PROMPT");
        item.setDimensions(List.of("PROMPT"));
        item.setInput(new LinkedHashMap<>(Map.of("message", caseId)));
        item.setTarget(new LinkedHashMap<>(Map.of("type", "AGENT", "agentId", "ops_assistant")));
        item.setExpected(new LinkedHashMap<>(Map.of("answerContains", List.of("ok"))));
        item.setChecks(List.of());
        item.setTags(List.of());
        item.setEnabled(enabled);
        return item;
    }
}

package com.md.agentplatform.server.evaluation;

import com.md.agentplatform.model.evaluation.EvaluationRequests;
import com.md.agentplatform.server.controlplane.store.ControlPlaneStore;
import com.md.agentplatform.server.evaluation.entity.EvaluationCaseEntity;
import com.md.agentplatform.server.evaluation.entity.EvaluationRunEntity;
import com.md.agentplatform.server.evaluation.entity.EvaluationSuiteEntity;
import com.md.agentplatform.server.evaluation.entity.EvaluationSuiteRunEntity;
import com.md.agentplatform.server.evaluation.mapper.EvaluationResultMapper;
import com.md.agentplatform.server.evaluation.mapper.EvaluationRunMapper;
import com.md.agentplatform.server.evaluation.mapper.EvaluationSuiteRunMapper;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.mockito.InOrder;

import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class EvaluationRunServiceTest {

    private final EvaluationRunMapper runMapper = mock(EvaluationRunMapper.class);
    private final EvaluationResultMapper resultMapper = mock(EvaluationResultMapper.class);
    private final EvaluationCaseService caseService = mock(EvaluationCaseService.class);
    private final EvaluationSchemaStore schema = mock(EvaluationSchemaStore.class);
    private final EvaluationExecutor executor = mock(EvaluationExecutor.class);
    private final ControlPlaneStore controlPlane = mock(ControlPlaneStore.class);
    private final EvaluationSuiteService suites = mock(EvaluationSuiteService.class);
    private final EvaluationSuiteRunMapper suiteRunMapper = mock(EvaluationSuiteRunMapper.class);

    private final EvaluationRunService service = new EvaluationRunService(
            runMapper,
            resultMapper,
            caseService,
            schema,
            executor,
            controlPlane,
            suites,
            suiteRunMapper);

    @Test
    void suiteRunFreezesVersionAndCasesBeforeExecutionStarts() {
        EvaluationSuiteEntity suite = new EvaluationSuiteEntity();
        suite.setSuiteId("es-1");
        suite.setSuiteKey("regression");
        suite.setName("发布回归集");
        suite.setVersion(3);
        EvaluationCaseEntity item = new EvaluationCaseEntity();
        item.setCaseId("c1");
        List<EvaluationCaseEntity> cases = List.of(item);
        List<Map<String, Object>> snapshot = List.of(Map.of(
                "caseId", "c1",
                "caseKey", "prompt-1",
                "name", "提示词基础检查"));
        when(suites.resolveForRun("es-1"))
                .thenReturn(new EvaluationSuiteService.ResolvedSuite(suite, cases));
        when(suites.snapshotCases(cases)).thenReturn(snapshot);

        var view = service.create(
                new EvaluationRequests.RunCreate(
                        null,
                        List.of(),
                        Map.of(),
                        null,
                        null,
                        "es-1"),
                "tester",
                "user-1");

        ArgumentCaptor<EvaluationRunEntity> runCaptor =
                ArgumentCaptor.forClass(EvaluationRunEntity.class);
        ArgumentCaptor<EvaluationSuiteRunEntity> linkCaptor =
                ArgumentCaptor.forClass(EvaluationSuiteRunEntity.class);
        verify(runMapper).insert(runCaptor.capture());
        verify(suiteRunMapper).insert(linkCaptor.capture());
        InOrder order = inOrder(suiteRunMapper, executor);
        order.verify(suiteRunMapper).insert(any(EvaluationSuiteRunEntity.class));
        order.verify(executor).startAsync(view.evalRunId());

        EvaluationRunEntity run = runCaptor.getValue();
        EvaluationSuiteRunEntity link = linkCaptor.getValue();
        assertThat(run.getName()).startsWith("发布回归集 v3 · ");
        assertThat(run.getCaseIds()).containsExactly("c1");
        assertThat(run.getTotalCases()).isEqualTo(1);
        assertThat(link.getSuiteId()).isEqualTo("es-1");
        assertThat(link.getSuiteVersion()).isEqualTo(3);
        assertThat(link.getCasesSnapshot()).isEqualTo(snapshot);
    }
}

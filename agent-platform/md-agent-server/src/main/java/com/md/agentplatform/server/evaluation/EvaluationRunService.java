package com.md.agentplatform.server.evaluation;

import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import com.md.agentplatform.model.common.response.PageResult;
import com.md.agentplatform.model.evaluation.EvaluationRequests;
import com.md.agentplatform.model.evaluation.EvaluationViews;
import com.md.agentplatform.server.common.PageQuery;
import com.md.agentplatform.model.agent.model.AgentDefinitionBundle;
import com.md.agentplatform.model.resource.entity.PromptEntity;
import com.md.agentplatform.server.controlplane.store.ControlPlaneStore;
import com.md.agentplatform.server.evaluation.entity.EvaluationCaseEntity;
import com.md.agentplatform.server.evaluation.entity.EvaluationResultEntity;
import com.md.agentplatform.server.evaluation.entity.EvaluationRunEntity;
import com.md.agentplatform.server.evaluation.entity.EvaluationSuiteRunEntity;
import com.md.agentplatform.server.evaluation.mapper.EvaluationResultMapper;
import com.md.agentplatform.server.evaluation.mapper.EvaluationRunMapper;
import com.md.agentplatform.server.evaluation.mapper.EvaluationSuiteRunMapper;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.web.server.ResponseStatusException;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/** 评测运行、结果聚合和版本对比。 */
@Service
public class EvaluationRunService {

    private final EvaluationRunMapper runMapper;
    private final EvaluationResultMapper resultMapper;
    private final EvaluationCaseService caseService;
    private final EvaluationSchemaStore schema;
    private final EvaluationExecutor executor;
    private final ControlPlaneStore controlPlane;
    private final EvaluationSuiteService suites;
    private final EvaluationSuiteRunMapper suiteRunMapper;

    public EvaluationRunService(
            EvaluationRunMapper runMapper,
            EvaluationResultMapper resultMapper,
            EvaluationCaseService caseService,
            EvaluationSchemaStore schema,
            EvaluationExecutor executor,
            ControlPlaneStore controlPlane,
            EvaluationSuiteService suites,
            EvaluationSuiteRunMapper suiteRunMapper) {
        this.runMapper = runMapper;
        this.resultMapper = resultMapper;
        this.caseService = caseService;
        this.schema = schema;
        this.executor = executor;
        this.controlPlane = controlPlane;
        this.suites = suites;
        this.suiteRunMapper = suiteRunMapper;
    }

    public EvaluationViews.RunView create(
            EvaluationRequests.RunCreate request,
            String actor,
            String userId) {
        schema.ensureSchema();
        if (request == null) {
            throw badRequest("评测运行内容不能为空");
        }
        EvaluationSuiteService.ResolvedSuite resolvedSuite = request.suiteId() == null
                || request.suiteId().isBlank() ? null : suites.resolveForRun(request.suiteId());
        List<EvaluationCaseEntity> cases = resolvedSuite == null
                ? caseService.entities(request.caseIds()) : resolvedSuite.cases();
        if (cases.isEmpty()) {
            throw badRequest("没有可运行的评测案例");
        }
        if (request.baselineRunId() != null && !request.baselineRunId().isBlank()
                && runMapper.selectById(request.baselineRunId()) == null) {
            throw badRequest("基线运行不存在: " + request.baselineRunId());
        }

        EvaluationRunEntity row = new EvaluationRunEntity();
        row.setEvalRunId("er-" + UUID.randomUUID().toString().replace("-", ""));
        String defaultName;
        if (resolvedSuite == null) {
            defaultName = "评测 " + nowLabel();
        } else {
            int version = resolvedSuite.suite().getVersion() == null
                    ? 1 : resolvedSuite.suite().getVersion();
            defaultName = resolvedSuite.suite().getName()
                    + " v" + version + " · " + nowLabel();
        }
        row.setName(request.name() == null || request.name().isBlank()
                ? defaultName : request.name().trim());
        row.setStatus("PENDING");
        row.setCaseIds(cases.stream().map(EvaluationCaseEntity::getCaseId).toList());
        row.setTotalCases(cases.size());
        row.setPassedCases(0);
        row.setFailedCases(0);
        row.setTarget(snapshotTarget(request.target()));
        row.setJudgeModelRef(blankToNull(request.judgeModelRef()));
        row.setBaselineRunId(blankToNull(request.baselineRunId()));
        row.setStartedAtMs(System.currentTimeMillis());
        row.setCreatedBy(actor == null || actor.isBlank() ? "console" : actor.trim());
        row.setCreatedUserId(userId == null || userId.isBlank() ? row.getCreatedBy() : userId.trim());
        runMapper.insert(row);
        if (resolvedSuite != null) {
            EvaluationSuiteRunEntity link = new EvaluationSuiteRunEntity();
            link.setEvalRunId(row.getEvalRunId());
            link.setSuiteId(resolvedSuite.suite().getSuiteId());
            link.setSuiteKey(resolvedSuite.suite().getSuiteKey());
            link.setSuiteName(resolvedSuite.suite().getName());
            link.setSuiteVersion(resolvedSuite.suite().getVersion() == null
                    ? 1 : resolvedSuite.suite().getVersion());
            link.setCasesSnapshot(suites.snapshotCases(cases));
            link.setCreatedAtMs(System.currentTimeMillis());
            suiteRunMapper.insert(link);
        }
        executor.startAsync(row.getEvalRunId());
        return view(row, List.of());
    }

    public PageResult<EvaluationViews.RunView> list(Integer page, Integer size) {
        schema.ensureSchema();
        PageQuery paging = PageQuery.of(page, size);
        long total = runMapper.selectCount(null);
        List<EvaluationRunEntity> rows = runMapper.selectList(
                Wrappers.<EvaluationRunEntity>lambdaQuery()
                        .orderByDesc(EvaluationRunEntity::getStartedAtMs)
                        .last("LIMIT " + paging.size() + " OFFSET " + paging.offset()));
        Map<String, List<EvaluationResultEntity>> byRun = Map.of();
        if (!rows.isEmpty()) {
            List<String> ids = rows.stream().map(EvaluationRunEntity::getEvalRunId).toList();
            byRun = resultMapper.selectList(Wrappers.<EvaluationResultEntity>lambdaQuery()
                            .in(EvaluationResultEntity::getEvalRunId, ids)
                            .orderByAsc(EvaluationResultEntity::getId))
                    .stream()
                    .collect(java.util.stream.Collectors.groupingBy(
                            EvaluationResultEntity::getEvalRunId, LinkedHashMap::new,
                            java.util.stream.Collectors.toList()));
        }
        final Map<String, List<EvaluationResultEntity>> resultsByRun = byRun;
        return PageResult.of(rows.stream()
                        .map(row -> view(row, resultsByRun.getOrDefault(row.getEvalRunId(), List.of())))
                        .toList(),
                total, paging.page(), paging.size());
    }

    public EvaluationViews.RunDetail detail(String evalRunId) {
        schema.ensureSchema();
        EvaluationRunEntity row = requireRun(evalRunId);
        List<EvaluationResultEntity> results = results(evalRunId);
        Map<String, EvaluationCaseEntity> casesById = results.isEmpty()
                ? Map.of()
                : suites.casesForRun(row)
                .stream().collect(java.util.stream.Collectors.toMap(
                        EvaluationCaseEntity::getCaseId, item -> item));
        return new EvaluationViews.RunDetail(
                view(row, results),
                dimensions(results, casesById),
                results.stream().map(item -> resultView(item, casesById.get(item.getCaseId())))
                        .toList());
    }

    public EvaluationViews.RunView cancel(String evalRunId) {
        schema.ensureSchema();
        EvaluationRunEntity row = requireRun(evalRunId);
        if ("PENDING".equals(row.getStatus()) || "RUNNING".equals(row.getStatus())) {
            row.setStatus("CANCELLED");
            row.setEndedAtMs(System.currentTimeMillis());
            runMapper.updateById(row);
        }
        return view(row, results(evalRunId));
    }

    public EvaluationViews.Comparison compare(String candidateRunId, String baselineRunId) {
        EvaluationViews.RunDetail candidate = detail(candidateRunId);
        EvaluationViews.RunDetail baseline = detail(baselineRunId);
        Map<String, EvaluationViews.DimensionStat> base = baseline.dimensions().stream()
                .collect(java.util.stream.Collectors.toMap(
                        EvaluationViews.DimensionStat::dimension, item -> item));
        List<EvaluationViews.DimensionDelta> dimensions = new ArrayList<>();
        for (EvaluationViews.DimensionStat current : candidate.dimensions()) {
            EvaluationViews.DimensionStat previous = base.get(current.dimension());
            if (previous == null) {
                previous = new EvaluationViews.DimensionStat(
                        current.dimension(), 0, 0, 0, 0, 0, 0);
            }
            dimensions.add(new EvaluationViews.DimensionDelta(
                    current.dimension(),
                    previous.passRate(),
                    current.passRate(),
                    round(current.passRate() - previous.passRate()),
                    current.averageElapsedMs() - previous.averageElapsedMs(),
                    current.inputTokens() - previous.inputTokens(),
                    current.outputTokens() - previous.outputTokens()));
        }
        EvaluationViews.RunView a = candidate.run();
        EvaluationViews.RunView b = baseline.run();
        return new EvaluationViews.Comparison(
                b, a,
                round(a.passRate() - b.passRate()),
                a.averageElapsedMs() - b.averageElapsedMs(),
                a.inputTokens() - b.inputTokens(),
                a.outputTokens() - b.outputTokens(),
                dimensions);
    }

    private EvaluationRunEntity requireRun(String evalRunId) {
        EvaluationRunEntity row = runMapper.selectById(evalRunId);
        if (row == null) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND, "评测运行不存在: " + evalRunId);
        }
        return row;
    }

    private List<EvaluationResultEntity> results(String evalRunId) {
        return resultMapper.selectList(Wrappers.<EvaluationResultEntity>lambdaQuery()
                .eq(EvaluationResultEntity::getEvalRunId, evalRunId)
                .orderByAsc(EvaluationResultEntity::getId));
    }

    private static EvaluationViews.RunView view(
            EvaluationRunEntity row,
            List<EvaluationResultEntity> results) {
        int total = row.getTotalCases() == null ? 0 : row.getTotalCases();
        int passed = row.getPassedCases() == null ? 0 : row.getPassedCases();
        int failed = row.getFailedCases() == null ? 0 : row.getFailedCases();
        long average = results.isEmpty() ? 0
                : Math.round(results.stream().mapToLong(EvaluationRunService::elapsed).average().orElse(0));
        long p95 = percentile95(results);
        long input = results.stream().mapToLong(item -> value(item.getInputTokens())).sum();
        long output = results.stream().mapToLong(item -> value(item.getOutputTokens())).sum();
        return new EvaluationViews.RunView(
                row.getEvalRunId(),
                row.getName(),
                row.getStatus(),
                total,
                passed,
                failed,
                total == 0 ? 0 : round(passed * 100.0 / total),
                average,
                p95,
                input,
                output,
                row.getTarget() == null ? Map.of() : new LinkedHashMap<>(row.getTarget()),
                row.getJudgeModelRef(),
                row.getBaselineRunId(),
                row.getStartedAtMs() == null ? 0 : row.getStartedAtMs(),
                row.getEndedAtMs(),
                row.getErrorMessage(),
                row.getCreatedBy());
    }

    private static List<EvaluationViews.DimensionStat> dimensions(
            List<EvaluationResultEntity> results,
            Map<String, EvaluationCaseEntity> casesById) {
        LinkedHashMap<String, List<EvaluationResultEntity>> grouped = new LinkedHashMap<>();
        for (EvaluationResultEntity result : results) {
            EvaluationCaseEntity item = casesById.get(result.getCaseId());
            List<String> dimensions = item == null || item.getDimensions() == null
                    ? List.of(result.getDimension()) : item.getDimensions();
            for (String dimension : dimensions) {
                grouped.computeIfAbsent(dimension, ignored -> new ArrayList<>()).add(result);
            }
        }
        return grouped.entrySet().stream().map(entry -> {
            List<EvaluationResultEntity> values = entry.getValue();
            int passed = (int) values.stream().filter(item -> Boolean.TRUE.equals(item.getPassed())).count();
            long average = Math.round(values.stream()
                    .mapToLong(EvaluationRunService::elapsed).average().orElse(0));
            return new EvaluationViews.DimensionStat(
                    entry.getKey(),
                    values.size(),
                    passed,
                    values.isEmpty() ? 0 : round(passed * 100.0 / values.size()),
                    average,
                    values.stream().mapToLong(item -> value(item.getInputTokens())).sum(),
                    values.stream().mapToLong(item -> value(item.getOutputTokens())).sum());
        }).toList();
    }

    private static EvaluationViews.ResultView resultView(
            EvaluationResultEntity row,
            EvaluationCaseEntity item) {
        return new EvaluationViews.ResultView(
                row.getId(),
                row.getEvalRunId(),
                row.getCaseId(),
                row.getCaseKey(),
                row.getCaseName(),
                row.getDimension(),
                item == null || item.getDimensions() == null
                        ? List.of(row.getDimension()) : item.getDimensions(),
                row.getStatus(),
                Boolean.TRUE.equals(row.getPassed()),
                row.getTraceRunId(),
                row.getRagQueryId(),
                row.getAnswer(),
                row.getEvidence() == null ? Map.of() : new LinkedHashMap<>(row.getEvidence()),
                row.getChecks() == null ? List.of() : row.getChecks(),
                row.getJudge() == null ? Map.of() : new LinkedHashMap<>(row.getJudge()),
                value(row.getElapsedMs()),
                value(row.getRetrievalElapsedMs()),
                value(row.getGenerationElapsedMs()),
                (int) value(row.getInputTokens()),
                (int) value(row.getOutputTokens()),
                row.getErrorMessage(),
                value(row.getCreatedAtMs()));
    }

    private static long percentile95(List<EvaluationResultEntity> results) {
        if (results.isEmpty()) {
            return 0;
        }
        List<Long> sorted = results.stream().map(EvaluationRunService::elapsed)
                .sorted(Comparator.naturalOrder()).toList();
        int index = Math.max(0, (int) Math.ceil(sorted.size() * 0.95) - 1);
        return sorted.get(index);
    }

    private static long elapsed(EvaluationResultEntity item) {
        return item.getElapsedMs() == null ? 0 : item.getElapsedMs();
    }

    private static long value(Number number) {
        return number == null ? 0 : number.longValue();
    }

    private static double round(double value) {
        return Math.round(value * 100.0) / 100.0;
    }

    private static String blankToNull(String value) {
        return value == null || value.isBlank() ? null : value.trim();
    }

    private Map<String, Object> snapshotTarget(Map<String, Object> requested) {
        LinkedHashMap<String, Object> target = requested == null
                ? new LinkedHashMap<>() : new LinkedHashMap<>(requested);
        Object rawAgent = target.get("agentId");
        String agentId = rawAgent == null ? null : String.valueOf(rawAgent).trim();
        if (agentId != null && !agentId.isBlank()) {
            var agent = controlPlane.findAgent(agentId);
            if (agent != null) {
                target.put("agentType", agent.getAgentType());
                target.put("agentVersion", agent.getVersion());
                target.put("agentPublishedVersion", agent.getPublishedVersion());
            }
            AgentDefinitionBundle bundle = controlPlane.loadAgentBundle(agentId);
            if (bundle != null && bundle.getRef() != null) {
                String promptKey = bundle.getRef().getPromptKey();
                target.put("promptKey", promptKey);
                if (promptKey != null && !promptKey.isBlank()) {
                    PromptEntity prompt = controlPlane.findPrompt(promptKey);
                    if (prompt != null) {
                        target.put("promptVersion", prompt.getVersion());
                        target.put("promptPublishedVersion", prompt.getPublishedVersion());
                    }
                }
                target.put("tools", bundle.getRef().getTools());
                target.put("skillNames", bundle.getRef().getSkillNames());
                target.put("mcpNames", bundle.getRef().getMcpNames());
            }
            if (bundle != null && bundle.getRuntime() != null
                    && bundle.getRuntime().getModelRef() != null) {
                target.putIfAbsent("agentModelRef", bundle.getRuntime().getModelRef());
            }
        }
        String workflowKey = textValue(target.get("workflowKey"));
        if (workflowKey != null) {
            var workflow = controlPlane.findWorkflow(workflowKey);
            if (workflow != null) {
                target.put("workflowVersion", workflow.getVersion());
                target.put("workflowPublishedVersion", workflow.getPublishedVersion());
            }
        }
        String modelRef = textValue(target.get("modelRef"));
        if (modelRef != null) {
            var model = controlPlane.findModel(modelRef);
            if (model != null) {
                target.put("modelVersion", model.getVersion());
                target.put("modelPublishedVersion", model.getPublishedVersion());
            }
        }
        target.put("snapshotAtMs", System.currentTimeMillis());
        return target;
    }

    private static String textValue(Object value) {
        return value == null || String.valueOf(value).isBlank()
                ? null : String.valueOf(value).trim();
    }

    private static ResponseStatusException badRequest(String message) {
        return new ResponseStatusException(HttpStatus.BAD_REQUEST, message);
    }

    private static String nowLabel() {
        return java.time.LocalDateTime.now()
                .format(java.time.format.DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm"));
    }
}

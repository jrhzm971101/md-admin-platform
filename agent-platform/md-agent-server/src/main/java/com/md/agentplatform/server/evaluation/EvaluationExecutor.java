package com.md.agentplatform.server.evaluation;

import com.md.agentplatform.model.chat.response.ChatStreamEvent;
import com.md.agentplatform.model.evaluation.EvaluationDimension;
import com.md.agentplatform.model.evaluation.EvaluationTarget;
import com.md.agentplatform.model.evaluation.EvaluationTargetType;
import com.md.agentplatform.model.rag.request.RagAnswerRequest;
import com.md.agentplatform.model.rag.response.RagAnswerResponse;
import com.md.agentplatform.model.rag.response.RagSearchHit;
import com.md.agentplatform.model.trace.model.AgentTraceRun;
import com.md.agentplatform.model.trace.response.AgentRunEvent;
import com.md.agentplatform.model.workflow.entity.WorkflowRunEntity;
import com.md.agentplatform.model.workflow.entity.WorkflowRunNodeEntity;
import com.md.agentplatform.server.chat.ChatStreamService;
import com.md.agentplatform.server.evaluation.entity.EvaluationCaseEntity;
import com.md.agentplatform.server.evaluation.entity.EvaluationResultEntity;
import com.md.agentplatform.server.evaluation.entity.EvaluationRunEntity;
import com.md.agentplatform.server.evaluation.mapper.EvaluationResultMapper;
import com.md.agentplatform.server.evaluation.mapper.EvaluationRunMapper;
import com.md.agentplatform.server.service.RagAnswerService;
import com.md.agentplatform.server.trace.AgentRunEventTranslator;
import com.md.agentplatform.server.trace.AgentTraceRegistry;
import com.md.agentplatform.server.workflow.WorkflowEngine;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.scheduling.annotation.Async;
import org.springframework.stereotype.Component;

import java.time.Duration;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicReference;

/** 串行执行一次评测，避免第一版因并发放大模型和工具成本。 */
@Component
public class EvaluationExecutor {

    private static final Logger log = LoggerFactory.getLogger(EvaluationExecutor.class);
    private static final Duration CASE_TIMEOUT = Duration.ofMinutes(5);

    private final EvaluationRunMapper runMapper;
    private final EvaluationResultMapper resultMapper;
    private final EvaluationCaseService caseService;
    private final ChatStreamService chatStreamService;
    private final RagAnswerService ragAnswerService;
    private final AgentTraceRegistry traceRegistry;
    private final EvaluationCheckEvaluator checkEvaluator;
    private final EvaluationJudgeService judgeService;
    private final EvaluationTargetResolver targetResolver;
    private final WorkflowEngine workflowEngine;
    private final ObjectMapper objectMapper;

    public EvaluationExecutor(
            EvaluationRunMapper runMapper,
            EvaluationResultMapper resultMapper,
            EvaluationCaseService caseService,
            ChatStreamService chatStreamService,
            RagAnswerService ragAnswerService,
            AgentTraceRegistry traceRegistry,
            EvaluationCheckEvaluator checkEvaluator,
            EvaluationJudgeService judgeService,
            EvaluationTargetResolver targetResolver,
            WorkflowEngine workflowEngine,
            ObjectMapper objectMapper) {
        this.runMapper = runMapper;
        this.resultMapper = resultMapper;
        this.caseService = caseService;
        this.chatStreamService = chatStreamService;
        this.ragAnswerService = ragAnswerService;
        this.traceRegistry = traceRegistry;
        this.checkEvaluator = checkEvaluator;
        this.judgeService = judgeService;
        this.targetResolver = targetResolver;
        this.workflowEngine = workflowEngine;
        this.objectMapper = objectMapper;
    }

    @Async("agentExecutor")
    public void startAsync(String evalRunId) {
        execute(evalRunId);
    }

    public void execute(String evalRunId) {
        EvaluationRunEntity run = runMapper.selectById(evalRunId);
        if (run == null || !"PENDING".equals(run.getStatus())) {
            return;
        }
        run.setStatus("RUNNING");
        runMapper.updateById(run);

        try {
            List<EvaluationCaseEntity> cases = caseService.entities(run.getCaseIds());
            run.setTotalCases(cases.size());
            run.setPassedCases(0);
            run.setFailedCases(0);
            runMapper.updateById(run);
            for (EvaluationCaseEntity item : cases) {
                EvaluationRunEntity current = runMapper.selectById(evalRunId);
                if (current == null || "CANCELLED".equals(current.getStatus())) {
                    return;
                }
                EvaluationResultEntity result = executeCase(run, item);
                resultMapper.insert(result);
                if (Boolean.TRUE.equals(result.getPassed())) {
                    run.setPassedCases(run.getPassedCases() + 1);
                } else {
                    run.setFailedCases(run.getFailedCases() + 1);
                }
                runMapper.updateById(run);
            }

            EvaluationRunEntity latest = runMapper.selectById(evalRunId);
            if (latest != null && "CANCELLED".equals(latest.getStatus())) {
                return;
            }
            run.setStatus("SUCCEEDED");
            run.setEndedAtMs(System.currentTimeMillis());
            runMapper.updateById(run);
            log.info("[Evaluation] 完成 run={} total={} passed={} failed={}",
                    evalRunId, run.getTotalCases(), run.getPassedCases(), run.getFailedCases());
        } catch (Exception e) {
            log.error("[Evaluation] 运行失败 run={}", evalRunId, e);
            run.setStatus("FAILED");
            run.setEndedAtMs(System.currentTimeMillis());
            run.setErrorMessage(summary(e));
            runMapper.updateById(run);
        }
    }

    private EvaluationResultEntity executeCase(
            EvaluationRunEntity run,
            EvaluationCaseEntity item) {
        long started = System.nanoTime();
        Map<String, Object> rawTarget = target(item, run);
        EvaluationTarget resolvedTarget = null;
        EvaluationExecutionEvidence evidence;
        try {
            List<EvaluationDimension> dimensions = (item.getDimensions() == null
                    ? List.of(item.getPrimaryDimension()) : item.getDimensions()).stream()
                    .map(EvaluationDimension::parse)
                    .toList();
            resolvedTarget = targetResolver.normalize(rawTarget, dimensions);
            evidence = switch (resolvedTarget.type()) {
                case AGENT, HARNESS_AGENT -> runAgent(run, item, resolvedTarget);
                case WORKFLOW -> runWorkflow(run, item, resolvedTarget);
                case RAG -> runRag(run, item, resolvedTarget);
                case MODEL -> throw new IllegalArgumentException(
                        "MODEL 目标尚未作为独立评测执行器开放");
            };
        } catch (Exception e) {
            evidence = failedEvidence(started, summary(e));
        }

        EvaluationCheckEvaluator.Outcome outcome = checkEvaluator.evaluate(item, evidence);
        List<Map<String, Object>> checkRows = new ArrayList<>(outcome.checks());
        boolean passed = outcome.passed()
                && (evidence.errorMessage() == null || evidence.errorMessage().isBlank());
        if (!passed && (evidence.errorMessage() != null && !evidence.errorMessage().isBlank())
                && checkRows.stream().noneMatch(row ->
                "EXECUTION_SUCCESS".equals(String.valueOf(row.get("type"))))) {
            LinkedHashMap<String, Object> execution = new LinkedHashMap<>();
            execution.put("type", "EXECUTION_SUCCESS");
            execution.put("label", "执行成功");
            execution.put("passed", false);
            execution.put("reason", evidence.errorMessage());
            execution.put("veto", true);
            checkRows.add(0, execution);
        }
        Map<String, Object> judge = null;
        if (run.getJudgeModelRef() != null && !run.getJudgeModelRef().isBlank()) {
            try {
                judge = judgeService.judge(item, evidence, run.getJudgeModelRef()).orElse(null);
            } catch (Exception e) {
                judge = Map.of(
                        "shadow", true,
                        "error", "影子判官执行失败: " + summary(e));
            }
        }

        EvaluationResultEntity result = new EvaluationResultEntity();
        result.setEvalRunId(run.getEvalRunId());
        result.setCaseId(item.getCaseId());
        result.setCaseKey(item.getCaseKey());
        result.setCaseName(item.getName());
        result.setDimension(item.getPrimaryDimension());
        result.setStatus(evidence.errorMessage() == null ? "SUCCEEDED" : "FAILED");
        result.setPassed(passed);
        result.setTraceRunId(evidence.traceRunId());
        result.setRagQueryId(evidence.ragQueryId());
        result.setAnswer(evidence.answer());
        result.setEvidence(evidenceMap(
                evidence,
                resolvedTarget == null ? rawTarget : resolvedTarget.asMap()));
        result.setChecks(List.copyOf(checkRows));
        result.setJudge(judge);
        result.setElapsedMs(evidence.elapsedMs());
        result.setRetrievalElapsedMs(evidence.retrievalElapsedMs());
        result.setGenerationElapsedMs(evidence.generationElapsedMs());
        result.setInputTokens(evidence.inputTokens());
        result.setOutputTokens(evidence.outputTokens());
        result.setErrorMessage(evidence.errorMessage());
        result.setCreatedAtMs(System.currentTimeMillis());
        return result;
    }

    private EvaluationExecutionEvidence runAgent(
            EvaluationRunEntity run,
            EvaluationCaseEntity item,
            EvaluationTarget target) {
        String agentId = target.agentId();
        if (agentId == null) {
            throw new IllegalArgumentException("Agent 评测必须在 target.agentId 指定已装配 Agent");
        }
        String message = inputText(item.getInput());
        String sessionId = "eval-" + run.getEvalRunId() + "-" + item.getCaseId();
        long started = System.nanoTime();
        StringBuilder answer = new StringBuilder();
        AtomicReference<String> runId = new AtomicReference<>();
        AtomicReference<String> failure = new AtomicReference<>();
        AtomicReference<Long> streamElapsed = new AtomicReference<>(0L);
        LinkedHashMap<String, Map<String, Object>> tools = new LinkedHashMap<>();
        LinkedHashMap<String, Map<String, Object>> subagents = new LinkedHashMap<>();

        chatStreamService.evaluate(agentId, message, sessionId, run.getCreatedUserId())
                .doOnNext(event -> consume(event, answer, runId, failure, streamElapsed, tools))
                .blockLast(CASE_TIMEOUT);

        String traceRunId = runId.get();
        AgentTraceRun trace = traceRunId == null ? null : traceRegistry.get(traceRunId);
        if (trace != null) {
            mergeTrace(trace, tools, subagents);
        }
        List<AgentTraceRun> childRuns = List.of();
        boolean waitTimedOut = false;
        if (target.type() == EvaluationTargetType.HARNESS_AGENT
                && traceRunId != null
                && Boolean.TRUE.equals(target.waitForSubagents())
                && hasAsyncSubagents(subagents)) {
            WaitResult waited = waitForChildren(
                    traceRunId,
                    target.subagentWaitMs() == null ? 300_000 : target.subagentWaitMs());
            childRuns = waited.runs();
            waitTimedOut = waited.timedOut();
            for (AgentTraceRun child : childRuns) {
                mergeTrace(child, tools, subagents);
            }
            completeSubagentRows(subagents, childRuns);
        }
        long elapsed = Math.max(streamElapsed.get(),
                Duration.ofNanos(System.nanoTime() - started).toMillis());
        List<Map<String, Object>> toolRows = new ArrayList<>(tools.values());
        List<String> loadedSkillIds = extractSkillIds(toolRows);
        LinkedHashMap<String, Object> extra = new LinkedHashMap<>();
        extra.put("agentType", trace == null ? null : trace.getAgentKind());
        extra.put("subagents", new ArrayList<>(subagents.values()));
        extra.put("childRuns", childRunRows(childRuns));
        extra.put("subagentWaitTimedOut", waitTimedOut);
        return new EvaluationExecutionEvidence(
                answer.toString().trim(),
                traceRunId,
                null,
                toolRows,
                loadedSkillIds,
                List.of(),
                elapsed,
                0,
                elapsed,
                trace == null ? 0 : trace.getInputTokens(),
                trace == null ? 0 : trace.getOutputTokens(),
                failure.get(),
                extra);
    }

    private EvaluationExecutionEvidence runRag(
            EvaluationRunEntity run,
            EvaluationCaseEntity item,
            EvaluationTarget target) {
        String mode = target.mode();
        String modelRef = target.modelRef();
        String agentId = target.agentId();
        int limit = target.limit() == null ? 8 : target.limit();
        String query = inputText(item.getInput());
        String sessionId = "eval-" + run.getEvalRunId() + "-" + item.getCaseId();
        RagAnswerResponse response = ragAnswerService.answerForEvaluation(
                new RagAnswerRequest(query, mode, modelRef, agentId, limit, sessionId),
                run.getCreatedUserId());

        LinkedHashMap<String, Map<String, Object>> tools = new LinkedHashMap<>();
        LinkedHashMap<String, Map<String, Object>> subagents = new LinkedHashMap<>();
        AgentTraceRun trace = response.runId() == null ? null : traceRegistry.get(response.runId());
        if (trace != null) {
            mergeTrace(trace, tools, subagents);
        }
        List<Map<String, Object>> sources = response.sources() == null
                ? List.of()
                : response.sources().stream().map(EvaluationExecutor::source).toList();
        List<Map<String, Object>> toolRows = new ArrayList<>(tools.values());
        return new EvaluationExecutionEvidence(
                response.answer(),
                response.runId(),
                response.queryId(),
                toolRows,
                extractSkillIds(toolRows),
                sources,
                response.elapsedMs(),
                response.retrievalElapsedMs(),
                response.generationElapsedMs(),
                trace == null ? response.inputTokens() : trace.getInputTokens(),
                trace == null ? response.outputTokens() : trace.getOutputTokens(),
                null,
                Map.of(
                        "agentType", trace == null ? "RAG" : trace.getAgentKind(),
                        "subagents", new ArrayList<>(subagents.values())));
    }

    private EvaluationExecutionEvidence runWorkflow(
            EvaluationRunEntity run,
            EvaluationCaseEntity item,
            EvaluationTarget target) {
        WorkflowRunEntity workflowRun = workflowEngine.run(
                target.workflowKey(),
                item.getInput(),
                run.getCreatedUserId(),
                "evaluation",
                run.getEvalRunId());
        List<WorkflowRunNodeEntity> nodes = workflowEngine.nodesOf(workflowRun.getRunId());
        List<Map<String, Object>> nodeRows = nodes.stream().map(node -> {
            LinkedHashMap<String, Object> row = new LinkedHashMap<>();
            row.put("nodeKey", node.getNodeKey());
            row.put("nodeType", node.getNodeType());
            row.put("state", node.getState());
            row.put("agentRunId", node.getAgentRunId());
            row.put("failureCode", node.getFailureCode());
            row.put("failureMessage", node.getFailureMessage());
            return (Map<String, Object>) row;
        }).toList();
        String lastAgentRunId = nodes.reversed().stream()
                .map(WorkflowRunNodeEntity::getAgentRunId)
                .filter(value -> value != null && !value.isBlank())
                .findFirst()
                .orElse(null);
        String answer;
        try {
            answer = objectMapper.writeValueAsString(
                    workflowRun.getOutput() == null ? Map.of() : workflowRun.getOutput());
        } catch (Exception e) {
            answer = String.valueOf(workflowRun.getOutput());
        }
        boolean failed = !WorkflowRunEntity.STATE_SUCCEEDED.equals(workflowRun.getState());
        long elapsed = workflowRun.getEndedAtMs() == null
                ? 0 : workflowRun.getEndedAtMs() - workflowRun.getStartedAtMs();
        LinkedHashMap<String, Object> extra = new LinkedHashMap<>();
        extra.put("workflowRunId", workflowRun.getRunId());
        extra.put("workflowKey", workflowRun.getWorkflowKey());
        extra.put("workflowRevision", workflowRun.getRevision());
        extra.put("workflowState", workflowRun.getState());
        extra.put("workflowNodes", nodeRows);
        return new EvaluationExecutionEvidence(
                answer,
                lastAgentRunId,
                null,
                List.of(),
                List.of(),
                List.of(),
                elapsed,
                0,
                elapsed,
                0,
                0,
                failed ? firstNonBlank(
                        workflowRun.getFailureMessage(), workflowRun.getFailureCode(),
                        "工作流执行失败") : null,
                new LinkedHashMap<>(extra));
    }

    private static void consume(
            ChatStreamEvent event,
            StringBuilder answer,
            AtomicReference<String> runId,
            AtomicReference<String> failure,
            AtomicReference<Long> elapsed,
            Map<String, Map<String, Object>> tools) {
        switch (event.type()) {
            case ChatStreamEvent.TYPE_RUN -> runId.set(text(event.data().get("runId")));
            case ChatStreamEvent.TYPE_DELTA -> answer.append(text(event.data().get("text")));
            case ChatStreamEvent.TYPE_ERROR -> failure.set(text(event.data().get("message")));
            case ChatStreamEvent.TYPE_CONFIRM ->
                    failure.set("评测请求触发了人工确认，首版不自动处理交互式工具");
            case ChatStreamEvent.TYPE_TOOL -> {
                String callId = text(event.data().get("callId"));
                String name = text(event.data().get("name"));
                if (callId == null || name == null) {
                    return;
                }
                Map<String, Object> row = tools.computeIfAbsent(callId, ignored -> {
                    LinkedHashMap<String, Object> value = new LinkedHashMap<>();
                    value.put("callId", callId);
                    value.put("name", name);
                    return value;
                });
                row.put("status", text(event.data().get("phase")));
            }
            case ChatStreamEvent.TYPE_DONE -> {
                Object value = event.data().get("elapsedMs");
                if (value instanceof Number number) {
                    elapsed.set(number.longValue());
                }
            }
            default -> {
            }
        }
    }

    private static void mergeTrace(
            AgentTraceRun trace,
            Map<String, Map<String, Object>> tools,
            Map<String, Map<String, Object>> subagents) {
        for (AgentRunEvent event : AgentRunEventTranslator.translate(trace)) {
            String key = trace.getRunId() + ":" + event.path();
            if (AgentRunEvent.KIND_SUBAGENT.equals(event.kind())) {
                mergeSubagent(trace, event, key, subagents);
                continue;
            }
            if (!AgentRunEvent.KIND_TOOL.equals(event.kind())) {
                continue;
            }
            String name = event.source();
            if (name == null || name.isBlank()) {
                continue;
            }
            Map<String, Object> row = tools.computeIfAbsent(key, ignored -> {
                LinkedHashMap<String, Object> value = new LinkedHashMap<>();
                value.put("runId", trace.getRunId());
                value.put("path", event.path());
                value.put("name", name);
                return value;
            });
            row.putIfAbsent("name", name);
            if (AgentRunEvent.TYPE_TOOL_STARTED.equals(event.type())) {
                row.put("status", "STARTED");
                if (event.payload() != null && event.payload().input() != null) {
                    row.put("input", event.payload().input());
                }
            } else if (AgentRunEvent.TYPE_TOOL_COMPLETED.equals(event.type())) {
                row.put("status", "COMPLETED");
                row.put("durationMs", event.durationMs());
                if (event.payload() != null && event.payload().output() != null) {
                    row.put("output", event.payload().output());
                }
            }
        }
    }

    private static void mergeSubagent(
            AgentTraceRun trace,
            AgentRunEvent event,
            String key,
            Map<String, Map<String, Object>> subagents) {
        String name = event.source();
        if (name == null || name.isBlank()) {
            return;
        }
        Map<String, Object> row = subagents.computeIfAbsent(key, ignored -> {
            LinkedHashMap<String, Object> value = new LinkedHashMap<>();
            value.put("parentRunId", trace.getRunId());
            value.put("path", event.path());
            value.put("name", name);
            value.put("label", event.label());
            value.put("mode", "SYNC");
            return value;
        });
        row.putIfAbsent("name", name);
        if (AgentRunEvent.TYPE_SUBAGENT_DISPATCHED.equals(event.type())) {
            row.put("dispatchStatus", event.status());
        } else if (AgentRunEvent.TYPE_SUBAGENT_COMPLETED.equals(event.type())) {
            row.put("dispatchStatus", event.status());
            if (event.payload() != null && event.payload().output() != null) {
                Map<String, Object> output = event.payload().output();
                row.put("output", output);
                putIfNotNull(row, "childSession", output.get("childSession"));
                putIfNotNull(row, "taskId", output.get("taskId"));
                Object dispatch = output.get("dispatchStatus");
                if (dispatch != null) {
                    String status = String.valueOf(dispatch);
                    row.put("mode", AgentRunEvent.BACKGROUND_DISPATCH_STATUSES.contains(status)
                            ? "ASYNC" : "SYNC");
                    row.put("completed", !AgentRunEvent.BACKGROUND_DISPATCH_STATUSES.contains(status)
                            && !"error".equalsIgnoreCase(event.status()));
                }
            }
        }
    }

    private static void putIfNotNull(
            Map<String, Object> target,
            String key,
            Object value) {
        if (value != null) {
            target.put(key, value);
        }
    }

    private static boolean hasAsyncSubagents(
            Map<String, Map<String, Object>> subagents) {
        return subagents.values().stream()
                .anyMatch(row -> "ASYNC".equals(String.valueOf(row.get("mode"))));
    }

    private WaitResult waitForChildren(String parentRunId, int waitMs) {
        long started = System.currentTimeMillis();
        long deadline = started + Math.max(1_000, waitMs);
        long graceEnd = Math.min(deadline, started + 5_000);
        List<AgentTraceRun> children = List.of();
        while (System.currentTimeMillis() < deadline) {
            children = traceRegistry.descendants(parentRunId, 8);
            boolean allTerminal = !children.isEmpty() && children.stream()
                    .noneMatch(EvaluationExecutor::activeRun);
            if (allTerminal) {
                return new WaitResult(children, false);
            }
            if (children.isEmpty() && System.currentTimeMillis() >= graceEnd) {
                return new WaitResult(List.of(), true);
            }
            try {
                Thread.sleep(200);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                return new WaitResult(children, true);
            }
        }
        return new WaitResult(children, true);
    }

    private static boolean activeRun(AgentTraceRun run) {
        return AgentTraceRun.STATUS_RUNNING.equals(run.getStatus());
    }

    private static void completeSubagentRows(
            Map<String, Map<String, Object>> subagents,
            List<AgentTraceRun> childRuns) {
        for (Map<String, Object> row : subagents.values()) {
            String childSession = text(row.get("childSession"));
            if (childSession == null) {
                continue;
            }
            childRuns.stream()
                    .filter(run -> childSession.equals(run.getSessionId()))
                    .findFirst()
                    .ifPresent(run -> {
                        row.put("childRunId", run.getRunId());
                        row.put("childRunStatus", run.getStatus());
                        row.put("completed", AgentTraceRun.STATUS_SUCCESS.equals(run.getStatus()));
                        row.put("elapsedMs", run.getEndedAtMs() - run.getStartedAtMs());
                        row.put("inputTokens", run.getInputTokens());
                        row.put("outputTokens", run.getOutputTokens());
                    });
        }
    }

    private static List<Map<String, Object>> childRunRows(List<AgentTraceRun> childRuns) {
        return childRuns.stream().map(run -> {
            LinkedHashMap<String, Object> row = new LinkedHashMap<>();
            row.put("runId", run.getRunId());
            row.put("parentRunId", run.getParentRunId());
            row.put("agentName", run.getAgentName());
            row.put("agentKind", run.getAgentKind());
            row.put("sessionId", run.getSessionId());
            row.put("status", run.getStatus());
            row.put("startedAtMs", run.getStartedAtMs());
            row.put("endedAtMs", run.getEndedAtMs());
            row.put("inputTokens", run.getInputTokens());
            row.put("outputTokens", run.getOutputTokens());
            row.put("error", run.getError());
            return (Map<String, Object>) row;
        }).toList();
    }

    private record WaitResult(List<AgentTraceRun> runs, boolean timedOut) {
    }

    private static List<String> extractSkillIds(List<Map<String, Object>> tools) {
        LinkedHashMap<String, Boolean> values = new LinkedHashMap<>();
        for (Map<String, Object> tool : tools) {
            String name = text(tool.get("name"));
            if (name == null || !name.toLowerCase().contains("skill")) {
                continue;
            }
            Object input = tool.get("input");
            if (input instanceof Map<?, ?> map) {
                for (String key : List.of("skillId", "skill_id", "skillName", "skill")) {
                    String value = text(map.get(key));
                    if (value != null) {
                        values.put(value, true);
                    }
                }
            }
        }
        return List.copyOf(values.keySet());
    }

    private static Map<String, Object> source(RagSearchHit hit) {
        LinkedHashMap<String, Object> row = new LinkedHashMap<>();
        row.put("chunkId", hit.chunkId());
        row.put("documentId", hit.documentId());
        row.put("title", hit.title());
        row.put("score", hit.score());
        row.put("sourceUrl", hit.sourceUrl());
        return row;
    }

    private static EvaluationExecutionEvidence failedEvidence(long started, String error) {
        return new EvaluationExecutionEvidence(
                "", null, null, List.of(), List.of(), List.of(),
                Duration.ofNanos(System.nanoTime() - started).toMillis(),
                0, 0, 0, 0, error, Map.of());
    }

    private static Map<String, Object> evidenceMap(
            EvaluationExecutionEvidence evidence,
            Map<String, Object> target) {
        LinkedHashMap<String, Object> map = new LinkedHashMap<>();
        map.put("target", target);
        map.put("tools", evidence.tools());
        map.put("skillIds", evidence.skillIds());
        map.put("sources", evidence.sources());
        map.putAll(evidence.extra());
        return map;
    }

    private static Map<String, Object> target(
            EvaluationCaseEntity item,
            EvaluationRunEntity run) {
        LinkedHashMap<String, Object> merged = new LinkedHashMap<>();
        if (item.getTarget() != null) {
            merged.putAll(item.getTarget());
        }
        if (run.getTarget() != null) {
            run.getTarget().forEach((key, value) -> {
                if (value != null) {
                    merged.put(key, value);
                }
            });
        }
        return merged;
    }

    private static String inputText(Map<String, Object> input) {
        for (String key : List.of("message", "query", "prompt", "task", "input")) {
            String value = text(input == null ? null : input.get(key));
            if (value != null) {
                return value;
            }
        }
        throw new IllegalArgumentException("Case.input 缺少 message/query/prompt/task");
    }

    private static int positiveInt(Object value, int fallback) {
        if (value instanceof Number number && number.intValue() > 0) {
            return number.intValue();
        }
        try {
            int parsed = Integer.parseInt(String.valueOf(value));
            return parsed > 0 ? parsed : fallback;
        } catch (Exception e) {
            return fallback;
        }
    }

    private static String text(Object value) {
        return value == null || String.valueOf(value).isBlank()
                ? null : String.valueOf(value).trim();
    }

    private static String firstNonBlank(String... values) {
        for (String value : values) {
            if (value != null && !value.isBlank()) {
                return value;
            }
        }
        return null;
    }

    private static String summary(Exception error) {
        return error.getClass().getSimpleName()
                + (error.getMessage() == null ? "" : ": " + error.getMessage());
    }
}

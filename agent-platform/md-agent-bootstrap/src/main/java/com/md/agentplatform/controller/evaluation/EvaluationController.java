package com.md.agentplatform.controller.evaluation;

import com.md.agentplatform.model.common.response.PageResult;
import com.md.agentplatform.model.dataaccess.model.DataRoleResourceType;
import com.md.agentplatform.model.evaluation.EvaluationRequests;
import com.md.agentplatform.model.evaluation.EvaluationViews;
import com.md.agentplatform.server.dataaccess.DataRoleAccessService;
import com.md.agentplatform.server.evaluation.EvaluationBundleService;
import com.md.agentplatform.server.evaluation.EvaluationCaseService;
import com.md.agentplatform.server.evaluation.EvaluationRunService;
import com.md.agentplatform.server.evaluation.EvaluationSuiteService;
import com.md.agentplatform.server.evaluation.entity.EvaluationCaseEntity;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import reactor.core.publisher.Mono;
import reactor.core.scheduler.Schedulers;

import java.util.List;
import java.util.Map;
import java.util.function.Supplier;

/**
 * 轻量质量评测 API。
 *
 * <p>Case 和 Run 都属于平台管理能力；运行 Agent 前仍校验目标 Agent 的数据权限。
 */
@RestController
@RequestMapping("/api/evaluations")
public class EvaluationController {

    private final EvaluationCaseService cases;
    private final EvaluationRunService runs;
    private final EvaluationSuiteService suites;
    private final EvaluationBundleService bundles;
    private final DataRoleAccessService access;

    public EvaluationController(
            EvaluationCaseService cases,
            EvaluationRunService runs,
            EvaluationSuiteService suites,
            EvaluationBundleService bundles,
            DataRoleAccessService access) {
        this.cases = cases;
        this.runs = runs;
        this.suites = suites;
        this.bundles = bundles;
        this.access = access;
    }

    /** 一键导入评测包：按稳定 Key 创建或更新案例与评测集。 */
    @PostMapping("/import")
    @PreAuthorize("@resourceAccessAuthorizer.hasPlatformPermission(authentication, 'agent:manage')")
    public Mono<EvaluationViews.ImportSummary> importBundle(
            @AuthenticationPrincipal Jwt jwt,
            @RequestBody EvaluationRequests.BundleImport request) {
        return blocking(() -> bundles.importPackage(
                request, access.actor(jwt, "console")));
    }

    @GetMapping("/cases")
    @PreAuthorize("@resourceAccessAuthorizer.hasPlatformPermission(authentication, 'agent:use')")
    public Mono<PageResult<EvaluationViews.CaseView>> listCases(
            @RequestParam(required = false) String keyword,
            @RequestParam(required = false) String dimension,
            @RequestParam(defaultValue = "1") int page,
            @RequestParam(defaultValue = "20") int size) {
        return blocking(() -> cases.list(keyword, dimension, page, size));
    }

    @GetMapping("/cases/{caseId}")
    @PreAuthorize("@resourceAccessAuthorizer.hasPlatformPermission(authentication, 'agent:use')")
    public Mono<EvaluationViews.CaseView> getCase(@PathVariable String caseId) {
        return blocking(() -> cases.get(caseId));
    }

    @PostMapping("/cases")
    @PreAuthorize("@resourceAccessAuthorizer.hasPlatformPermission(authentication, 'agent:manage')")
    public Mono<ResponseEntity<EvaluationViews.CaseView>> createCase(
            @RequestBody EvaluationRequests.CaseUpsert request) {
        return blocking(() -> ResponseEntity.status(HttpStatus.CREATED)
                .body(cases.create(request)));
    }

    @PutMapping("/cases/{caseId}")
    @PreAuthorize("@resourceAccessAuthorizer.hasPlatformPermission(authentication, 'agent:manage')")
    public Mono<EvaluationViews.CaseView> updateCase(
            @PathVariable String caseId,
            @RequestBody EvaluationRequests.CaseUpsert request) {
        return blocking(() -> cases.update(caseId, request));
    }

    @DeleteMapping("/cases/{caseId}")
    @PreAuthorize("@resourceAccessAuthorizer.hasPlatformPermission(authentication, 'agent:manage')")
    public Mono<Map<String, String>> deleteCase(@PathVariable String caseId) {
        return blocking(() -> {
            cases.delete(caseId);
            return Map.of("deleted", caseId);
        });
    }

    @GetMapping("/suites")
    @PreAuthorize("@resourceAccessAuthorizer.hasPlatformPermission(authentication, 'agent:use')")
    public Mono<PageResult<EvaluationViews.SuiteView>> listSuites(
            @RequestParam(required = false) String keyword,
            @RequestParam(defaultValue = "1") int page,
            @RequestParam(defaultValue = "20") int size) {
        return blocking(() -> suites.list(keyword, page, size));
    }

    @GetMapping("/suites/{suiteId}")
    @PreAuthorize("@resourceAccessAuthorizer.hasPlatformPermission(authentication, 'agent:use')")
    public Mono<EvaluationViews.SuiteView> getSuite(@PathVariable String suiteId) {
        return blocking(() -> suites.get(suiteId));
    }

    @PostMapping("/suites")
    @PreAuthorize("@resourceAccessAuthorizer.hasPlatformPermission(authentication, 'agent:manage')")
    public Mono<ResponseEntity<EvaluationViews.SuiteView>> createSuite(
            @AuthenticationPrincipal Jwt jwt,
            @RequestBody EvaluationRequests.SuiteUpsert request) {
        return blocking(() -> ResponseEntity.status(HttpStatus.CREATED)
                .body(suites.create(request, access.actor(jwt, "console"))));
    }

    @PutMapping("/suites/{suiteId}")
    @PreAuthorize("@resourceAccessAuthorizer.hasPlatformPermission(authentication, 'agent:manage')")
    public Mono<EvaluationViews.SuiteView> updateSuite(
            @AuthenticationPrincipal Jwt jwt,
            @PathVariable String suiteId,
            @RequestBody EvaluationRequests.SuiteUpsert request) {
        return blocking(() -> suites.update(
                suiteId, request, access.actor(jwt, "console")));
    }

    @DeleteMapping("/suites/{suiteId}")
    @PreAuthorize("@resourceAccessAuthorizer.hasPlatformPermission(authentication, 'agent:manage')")
    public Mono<Map<String, String>> deleteSuite(@PathVariable String suiteId) {
        return blocking(() -> {
            suites.delete(suiteId);
            return Map.of("deleted", suiteId);
        });
    }

    /** 一键运行评测集：使用各案例自身目标，不再要求逐条选择案例。 */
    @PostMapping("/suites/{suiteId}/run")
    @PreAuthorize("@resourceAccessAuthorizer.hasPlatformPermission(authentication, 'agent:use')")
    public Mono<ResponseEntity<EvaluationViews.RunView>> runSuite(
            @AuthenticationPrincipal Jwt jwt,
            @PathVariable String suiteId) {
        return blocking(() -> {
            EvaluationSuiteService.ResolvedSuite resolved = suites.resolveForRun(suiteId);
            for (EvaluationCaseEntity item : resolved.cases()) {
                requireTargetAccess(jwt, mergedTarget(item, Map.of()));
            }
            EvaluationRequests.RunCreate request = new EvaluationRequests.RunCreate(
                    null, List.of(), Map.of(), null, null, suiteId);
            return ResponseEntity.status(HttpStatus.ACCEPTED).body(runs.create(
                    request,
                    access.actor(jwt, "console"),
                    access.userId(jwt, "console")));
        });
    }

    @GetMapping("/runs")
    @PreAuthorize("@resourceAccessAuthorizer.hasPlatformPermission(authentication, 'agent:use')")
    public Mono<PageResult<EvaluationViews.RunView>> listRuns(
            @RequestParam(defaultValue = "1") int page,
            @RequestParam(defaultValue = "20") int size) {
        return blocking(() -> runs.list(page, size));
    }

    @PostMapping("/runs")
    @PreAuthorize("@resourceAccessAuthorizer.hasPlatformPermission(authentication, 'agent:use')")
    public Mono<ResponseEntity<EvaluationViews.RunView>> createRun(
            @AuthenticationPrincipal Jwt jwt,
            @RequestBody EvaluationRequests.RunCreate request) {
        return blocking(() -> {
            if (request != null) {
                List<EvaluationCaseEntity> targets = request.suiteId() != null
                        && !request.suiteId().isBlank()
                        ? suites.resolveForRun(request.suiteId()).cases()
                        : cases.entities(request.caseIds());
                for (EvaluationCaseEntity item : targets) {
                    requireTargetAccess(jwt, mergedTarget(item, request.target()));
                }
            }
            if (request != null && request.judgeModelRef() != null
                    && !request.judgeModelRef().isBlank()) {
                access.requireResourceAccess(
                        jwt, DataRoleResourceType.MODEL, request.judgeModelRef().trim());
            }
            return ResponseEntity.status(HttpStatus.ACCEPTED).body(runs.create(
                    request,
                    access.actor(jwt, "console"),
                    access.userId(jwt, "console")));
        });
    }

    @GetMapping("/runs/{evalRunId}")
    @PreAuthorize("@resourceAccessAuthorizer.hasPlatformPermission(authentication, 'agent:use')")
    public Mono<EvaluationViews.RunDetail> runDetail(@PathVariable String evalRunId) {
        return blocking(() -> runs.detail(evalRunId));
    }

    @PostMapping("/runs/{evalRunId}/cancel")
    @PreAuthorize("@resourceAccessAuthorizer.hasPlatformPermission(authentication, 'agent:use')")
    public Mono<EvaluationViews.RunView> cancel(@PathVariable String evalRunId) {
        return blocking(() -> runs.cancel(evalRunId));
    }

    @GetMapping("/runs/{evalRunId}/compare")
    @PreAuthorize("@resourceAccessAuthorizer.hasPlatformPermission(authentication, 'agent:use')")
    public Mono<EvaluationViews.Comparison> compare(
            @PathVariable String evalRunId,
            @RequestParam String baselineRunId) {
        return blocking(() -> runs.compare(evalRunId, baselineRunId));
    }

    private void requireTargetAccess(Jwt jwt, Map<String, Object> target) {
        String type = text(target, "type");
        switch (type) {
            case "AGENT" -> access.requireAgentInvocation(jwt, required(target, "agentId"));
            case "HARNESS_AGENT" ->
                    access.requireAgentInvocation(jwt, required(target, "agentId"));
            case "MODEL" -> access.requireResourceAccess(
                    jwt, DataRoleResourceType.MODEL, required(target, "modelRef"));
            case "WORKFLOW" -> access.requireResourceAccess(
                    jwt, DataRoleResourceType.WORKFLOW, required(target, "workflowKey"));
            case "RAG" -> {
                String mode = required(target, "mode");
                if ("MODEL".equals(mode)) {
                    access.requireResourceAccess(
                            jwt, DataRoleResourceType.MODEL, required(target, "modelRef"));
                } else if ("AGENT".equals(mode)) {
                    access.requireAgentInvocation(jwt, required(target, "agentId"));
                } else {
                    throw new IllegalArgumentException("RAG 目标 mode 只能是 MODEL 或 AGENT");
                }
            }
            default -> throw new IllegalArgumentException("未知评测目标类型: " + type);
        }
    }

    private static String required(Map<String, Object> target, String key) {
        String value = text(target, key);
        if (value == null) {
            throw new IllegalArgumentException("评测目标缺少 " + key);
        }
        return value;
    }

    private static String text(Map<String, Object> target, String key) {
        Object value = target == null ? null : target.get(key);
        return value == null || String.valueOf(value).isBlank()
                ? null : String.valueOf(value).trim();
    }

    private static Map<String, Object> mergedTarget(
            EvaluationCaseEntity item,
            Map<String, Object> override) {
        java.util.LinkedHashMap<String, Object> target = new java.util.LinkedHashMap<>();
        if (item.getTarget() != null) {
            target.putAll(item.getTarget());
        }
        if (override != null) {
            override.forEach((key, value) -> {
                if (value != null) {
                    target.put(key, value);
                }
            });
        }
        return target;
    }

    private static <T> Mono<T> blocking(Supplier<T> work) {
        return Mono.fromCallable(work::get).subscribeOn(Schedulers.boundedElastic());
    }
}

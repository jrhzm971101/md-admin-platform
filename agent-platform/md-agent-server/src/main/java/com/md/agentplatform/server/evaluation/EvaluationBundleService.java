package com.md.agentplatform.server.evaluation;

import com.md.agentplatform.model.evaluation.EvaluationRequests;
import com.md.agentplatform.model.evaluation.EvaluationViews;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/** 评测包导入：一个文件同时创建/更新案例和评测集。 */
@Service
public class EvaluationBundleService {

    private final EvaluationSchemaStore schema;
    private final EvaluationCaseService cases;
    private final EvaluationSuiteService suites;

    public EvaluationBundleService(
            EvaluationSchemaStore schema,
            EvaluationCaseService cases,
            EvaluationSuiteService suites) {
        this.schema = schema;
        this.cases = cases;
        this.suites = suites;
    }

    @Transactional
    public EvaluationViews.ImportSummary importPackage(
            EvaluationRequests.BundleImport request,
            String actor) {
        schema.ensureSchema();
        if (request == null) {
            throw badRequest("评测包内容不能为空");
        }
        List<EvaluationRequests.CaseUpsert> caseItems = request.cases() == null
                ? List.of() : request.cases();
        List<EvaluationRequests.SuiteImport> suiteItems = request.suites() == null
                ? List.of() : request.suites();
        if (caseItems.isEmpty() && suiteItems.isEmpty()) {
            throw badRequest("评测包至少包含一个评测案例或评测集");
        }
        validateCaseKeys(caseItems);
        validateSuiteKeys(suiteItems);

        Map<String, String> caseIdsByKey = new LinkedHashMap<>();
        List<String> caseIds = new ArrayList<>();
        int createdCases = 0;
        int updatedCases = 0;
        for (EvaluationRequests.CaseUpsert item : caseItems) {
            EvaluationCaseService.ImportOutcome outcome = cases.importOrUpdate(item);
            caseIdsByKey.put(item.caseKey().trim(), outcome.caseId());
            caseIds.add(outcome.caseId());
            if (outcome.created()) {
                createdCases += 1;
            } else {
                updatedCases += 1;
            }
        }

        List<String> suiteIds = new ArrayList<>();
        int createdSuites = 0;
        int updatedSuites = 0;
        for (EvaluationRequests.SuiteImport item : suiteItems) {
            EvaluationSuiteService.ImportOutcome outcome = suites.importFromPackage(
                    item, caseIdsByKey, actor);
            suiteIds.add(outcome.suiteId());
            if (outcome.created()) {
                createdSuites += 1;
            } else {
                updatedSuites += 1;
            }
        }
        return new EvaluationViews.ImportSummary(
                caseItems.size(),
                suiteItems.size(),
                createdCases,
                updatedCases,
                createdSuites,
                updatedSuites,
                List.copyOf(caseIds),
                List.copyOf(suiteIds));
    }

    private static void validateCaseKeys(List<EvaluationRequests.CaseUpsert> items) {
        Set<String> keys = new LinkedHashSet<>();
        for (EvaluationRequests.CaseUpsert item : items) {
            String key = item == null ? null : text(item.caseKey());
            if (key == null) {
                throw badRequest("评测包内的评测案例必须填写 caseKey");
            }
            if (!keys.add(key)) {
                throw badRequest("评测包包含重复的 caseKey: " + key);
            }
        }
    }

    private static void validateSuiteKeys(List<EvaluationRequests.SuiteImport> items) {
        Set<String> keys = new LinkedHashSet<>();
        for (EvaluationRequests.SuiteImport item : items) {
            String key = item == null ? null : text(item.suiteKey());
            if (key == null) {
                throw badRequest("评测包内的评测集必须填写 suiteKey");
            }
            if (!keys.add(key)) {
                throw badRequest("评测包包含重复的 suiteKey: " + key);
            }
        }
    }

    private static String text(String value) {
        return value == null || value.isBlank() ? null : value.trim();
    }

    private static ResponseStatusException badRequest(String message) {
        return new ResponseStatusException(HttpStatus.BAD_REQUEST, message);
    }
}

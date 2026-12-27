package com.md.agentplatform.server.evaluation;

import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.md.agentplatform.model.common.response.PageResult;
import com.md.agentplatform.model.evaluation.EvaluationRequests;
import com.md.agentplatform.model.evaluation.EvaluationViews;
import com.md.agentplatform.server.common.PageQuery;
import com.md.agentplatform.server.evaluation.entity.EvaluationCaseEntity;
import com.md.agentplatform.server.evaluation.entity.EvaluationRunEntity;
import com.md.agentplatform.server.evaluation.entity.EvaluationSuiteCaseEntity;
import com.md.agentplatform.server.evaluation.entity.EvaluationSuiteEntity;
import com.md.agentplatform.server.evaluation.entity.EvaluationSuiteRunEntity;
import com.md.agentplatform.server.evaluation.mapper.EvaluationSuiteCaseMapper;
import com.md.agentplatform.server.evaluation.mapper.EvaluationSuiteMapper;
import com.md.agentplatform.server.evaluation.mapper.EvaluationSuiteRunMapper;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.web.server.ResponseStatusException;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/** 可复用评测集：维护固定的有序 Case 成员，并在运行时冻结案例快照。 */
@Service
public class EvaluationSuiteService {

    private final EvaluationSuiteMapper suiteMapper;
    private final EvaluationSuiteCaseMapper memberMapper;
    private final EvaluationSuiteRunMapper suiteRunMapper;
    private final EvaluationCaseService caseService;
    private final EvaluationSchemaStore schema;
    private final ObjectMapper objectMapper;

    public EvaluationSuiteService(
            EvaluationSuiteMapper suiteMapper,
            EvaluationSuiteCaseMapper memberMapper,
            EvaluationSuiteRunMapper suiteRunMapper,
            EvaluationCaseService caseService,
            EvaluationSchemaStore schema,
            ObjectMapper objectMapper) {
        this.suiteMapper = suiteMapper;
        this.memberMapper = memberMapper;
        this.suiteRunMapper = suiteRunMapper;
        this.caseService = caseService;
        this.schema = schema;
        this.objectMapper = objectMapper;
    }

    public PageResult<EvaluationViews.SuiteView> list(
            String keyword, Integer page, Integer size) {
        schema.ensureSchema();
        PageQuery paging = PageQuery.of(page, size);
        var query = Wrappers.<EvaluationSuiteEntity>lambdaQuery();
        if (keyword != null && !keyword.isBlank()) {
            String value = keyword.trim();
            query.and(w -> w.like(EvaluationSuiteEntity::getName, value)
                    .or().like(EvaluationSuiteEntity::getSuiteKey, value));
        }
        long total = suiteMapper.selectCount(query);
        List<EvaluationSuiteEntity> rows = suiteMapper.selectList(query
                .orderByDesc(EvaluationSuiteEntity::getUpdatedAtMs)
                .last("LIMIT " + paging.size() + " OFFSET " + paging.offset()));
        Map<String, List<String>> members = memberIds(rows.stream()
                .map(EvaluationSuiteEntity::getSuiteId).toList());
        return PageResult.of(rows.stream()
                        .map(row -> view(row, members.getOrDefault(row.getSuiteId(), List.of())))
                        .toList(),
                total, paging.page(), paging.size());
    }

    public EvaluationViews.SuiteView get(String suiteId) {
        schema.ensureSchema();
        EvaluationSuiteEntity row = requireSuite(suiteId);
        return view(row, memberIds(List.of(suiteId)).getOrDefault(suiteId, List.of()));
    }

    public EvaluationViews.SuiteView create(
            EvaluationRequests.SuiteUpsert request,
            String actor) {
        schema.ensureSchema();
        EvaluationSuiteEntity row = new EvaluationSuiteEntity();
        row.setSuiteId("es-" + compactUuid());
        row.setVersion(1);
        row.setCreatedAtMs(System.currentTimeMillis());
        String operator = actor(actor);
        row.setCreatedBy(operator);
        row.setUpdatedBy(operator);
        apply(row, request, true);
        suiteMapper.insert(row);
        replaceMembers(row.getSuiteId(), validatedCaseIds(request.caseIds()));
        return view(row, memberIds(List.of(row.getSuiteId()))
                .getOrDefault(row.getSuiteId(), List.of()));
    }

    public EvaluationViews.SuiteView update(
            String suiteId,
            EvaluationRequests.SuiteUpsert request,
            String actor) {
        schema.ensureSchema();
        EvaluationSuiteEntity row = requireSuite(suiteId);
        apply(row, request, false);
        row.setVersion((row.getVersion() == null ? 1 : row.getVersion()) + 1);
        row.setUpdatedBy(actor(actor));
        suiteMapper.updateById(row);
        List<String> caseIds = validatedCaseIds(request.caseIds());
        replaceMembers(suiteId, caseIds);
        return view(row, caseIds);
    }

    public void delete(String suiteId) {
        schema.ensureSchema();
        requireSuite(suiteId);
        memberMapper.delete(Wrappers.<EvaluationSuiteCaseEntity>lambdaQuery()
                .eq(EvaluationSuiteCaseEntity::getSuiteId, suiteId));
        suiteMapper.deleteById(suiteId);
    }

    /** 评测包导入：按 suiteKey 幂等更新，并用 caseKey 到 caseId 的映射组装成员顺序。 */
    public ImportOutcome importFromPackage(
            EvaluationRequests.SuiteImport request,
            Map<String, String> caseIdsByKey,
            String actor) {
        schema.ensureSchema();
        if (request == null) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "评测集导入内容不能为空");
        }
        String suiteKey = text(request.suiteKey());
        if (suiteKey == null) {
            throw new ResponseStatusException(
                    HttpStatus.BAD_REQUEST, "评测包内的评测集必须填写 suiteKey");
        }
        List<String> caseKeys = request.caseKeys() == null
                ? List.of() : request.caseKeys().stream().map(EvaluationSuiteService::text).toList();
        if (caseKeys.isEmpty() || caseKeys.stream().anyMatch(java.util.Objects::isNull)) {
            throw new ResponseStatusException(
                    HttpStatus.BAD_REQUEST, "评测集必须引用至少一个有效 caseKey: " + suiteKey);
        }
        List<String> missing = caseKeys.stream()
                .filter(key -> !caseIdsByKey.containsKey(key))
                .distinct()
                .toList();
        if (!missing.isEmpty()) {
            throw new ResponseStatusException(
                    HttpStatus.BAD_REQUEST,
                    "评测集 " + suiteKey + " 引用了不存在的案例: " + String.join(", ", missing));
        }
        List<String> caseIds = caseKeys.stream().map(caseIdsByKey::get).toList();
        EvaluationRequests.SuiteUpsert upsert = new EvaluationRequests.SuiteUpsert(
                suiteKey,
                request.name(),
                request.description(),
                caseIds,
                request.enabled());
        EvaluationSuiteEntity existing = suiteMapper.selectOne(
                Wrappers.<EvaluationSuiteEntity>lambdaQuery()
                        .eq(EvaluationSuiteEntity::getSuiteKey, suiteKey));
        if (existing == null) {
            return new ImportOutcome(create(upsert, actor).suiteId(), true);
        }
        return new ImportOutcome(update(existing.getSuiteId(), upsert, actor).suiteId(), false);
    }

    /**
     * 一键运行解析：只取当前启用案例，顺序沿用评测集成员顺序。
     * 评测集停用或没有启用案例时拒绝执行。
     */
    public ResolvedSuite resolveForRun(String suiteId) {
        schema.ensureSchema();
        EvaluationSuiteEntity suite = requireSuite(suiteId);
        if (!Boolean.TRUE.equals(suite.getEnabled())) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "评测集已停用: " + suiteId);
        }
        List<String> caseIds = memberIds(List.of(suiteId)).getOrDefault(suiteId, List.of());
        List<EvaluationCaseEntity> cases = caseService.entities(caseIds).stream()
                .filter(item -> Boolean.TRUE.equals(item.getEnabled()))
                .toList();
        if (cases.isEmpty()) {
            throw new ResponseStatusException(
                    HttpStatus.BAD_REQUEST, "评测集中没有启用案例: " + suiteId);
        }
        return new ResolvedSuite(suite, cases);
    }

    public List<Map<String, Object>> snapshotCases(List<EvaluationCaseEntity> cases) {
        List<Map<String, Object>> result = new ArrayList<>();
        for (EvaluationCaseEntity item : cases) {
            LinkedHashMap<String, Object> row = new LinkedHashMap<>();
            row.put("caseId", item.getCaseId());
            row.put("caseKey", item.getCaseKey());
            row.put("name", item.getName());
            row.put("primaryDimension", item.getPrimaryDimension());
            row.put("dimensions", item.getDimensions());
            row.put("input", item.getInput());
            row.put("target", item.getTarget());
            row.put("expected", item.getExpected());
            row.put("checks", item.getChecks());
            row.put("tags", item.getTags());
            row.put("enabled", item.getEnabled());
            result.add(row);
        }
        // 经过一次序列化确保快照是脱离实体的纯 JSON 数据。
        try {
            return objectMapper.convertValue(
                    result,
                    objectMapper.getTypeFactory().constructCollectionType(
                            List.class, Map.class));
        } catch (Exception e) {
            throw new IllegalStateException("评测集案例快照序列化失败", e);
        }
    }

    /**
     * 还原一次运行启动时冻结的案例内容。
     *
     * <p>执行器和结果页都必须读取这里的数据，不能用 Case 表里的当前版本替代，
     * 否则排队期间修改或删除 Case 会改变已经启动的那次评测。
     */
    public List<EvaluationCaseEntity> restoreCases(List<Map<String, Object>> snapshot) {
        if (snapshot == null || snapshot.isEmpty()) {
            return List.of();
        }
        return snapshot.stream()
                .map(row -> objectMapper.convertValue(row, EvaluationCaseEntity.class))
                .toList();
    }

    /** 评测集运行读冻结快照；临时批量运行继续读取当前 Case。 */
    public List<EvaluationCaseEntity> casesForRun(EvaluationRunEntity run) {
        EvaluationSuiteRunEntity link = suiteRunMapper.selectOne(
                Wrappers.<EvaluationSuiteRunEntity>lambdaQuery()
                        .eq(EvaluationSuiteRunEntity::getEvalRunId, run.getEvalRunId()));
        if (link != null && link.getCasesSnapshot() != null) {
            return restoreCases(link.getCasesSnapshot());
        }
        return caseService.entities(run.getCaseIds());
    }

    private void apply(
            EvaluationSuiteEntity row,
            EvaluationRequests.SuiteUpsert request,
            boolean creating) {
        if (request == null) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "评测集内容不能为空");
        }
        String name = text(request.name());
        if (name == null) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "评测集名称不能为空");
        }
        String key = text(request.suiteKey());
        if (creating && key == null) {
            key = "suite-" + compactUuid();
        }
        if (key != null) {
            row.setSuiteKey(key);
        }
        row.setName(name);
        row.setDescription(text(request.description()));
        row.setEnabled(request.enabled() == null || request.enabled());
        row.setUpdatedAtMs(System.currentTimeMillis());
    }

    private List<String> validatedCaseIds(List<String> requested) {
        if (requested == null || requested.isEmpty()) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "评测集至少包含一个评测案例");
        }
        List<String> ids = new ArrayList<>(new LinkedHashSet<>(
                requested.stream().filter(value -> value != null && !value.isBlank()).toList()));
        if (ids.isEmpty()) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "评测集至少包含一个评测案例");
        }
        List<EvaluationCaseEntity> existing = caseService.entities(ids);
        if (existing.size() != ids.size()) {
            List<String> found = existing.stream().map(EvaluationCaseEntity::getCaseId).toList();
            List<String> missing = ids.stream().filter(id -> !found.contains(id)).toList();
            throw new ResponseStatusException(
                    HttpStatus.BAD_REQUEST, "评测案例不存在: " + String.join(", ", missing));
        }
        return ids;
    }

    private void replaceMembers(String suiteId, List<String> caseIds) {
        memberMapper.delete(Wrappers.<EvaluationSuiteCaseEntity>lambdaQuery()
                .eq(EvaluationSuiteCaseEntity::getSuiteId, suiteId));
        for (int index = 0; index < caseIds.size(); index++) {
            EvaluationSuiteCaseEntity member = new EvaluationSuiteCaseEntity();
            member.setSuiteId(suiteId);
            member.setCaseId(caseIds.get(index));
            member.setSortOrder(index);
            memberMapper.insert(member);
        }
    }

    private Map<String, List<String>> memberIds(List<String> suiteIds) {
        if (suiteIds.isEmpty()) {
            return Map.of();
        }
        LinkedHashMap<String, List<String>> result = new LinkedHashMap<>();
        memberMapper.selectList(Wrappers.<EvaluationSuiteCaseEntity>lambdaQuery()
                        .in(EvaluationSuiteCaseEntity::getSuiteId, suiteIds)
                        .orderByAsc(EvaluationSuiteCaseEntity::getSortOrder))
                .forEach(member -> result.computeIfAbsent(
                        member.getSuiteId(), ignored -> new ArrayList<>())
                        .add(member.getCaseId()));
        return result;
    }

    private EvaluationSuiteEntity requireSuite(String suiteId) {
        EvaluationSuiteEntity row = suiteMapper.selectById(suiteId);
        if (row == null) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND, "评测集不存在: " + suiteId);
        }
        return row;
    }

    private static EvaluationViews.SuiteView view(
            EvaluationSuiteEntity row,
            List<String> caseIds) {
        return new EvaluationViews.SuiteView(
                row.getSuiteId(),
                row.getSuiteKey(),
                row.getName(),
                row.getDescription(),
                row.getVersion() == null ? 1 : row.getVersion(),
                Boolean.TRUE.equals(row.getEnabled()),
                List.copyOf(caseIds),
                row.getCreatedAtMs() == null ? 0 : row.getCreatedAtMs(),
                row.getUpdatedAtMs() == null ? 0 : row.getUpdatedAtMs(),
                row.getCreatedBy(),
                row.getUpdatedBy());
    }

    private static String text(String value) {
        return value == null || value.isBlank() ? null : value.trim();
    }

    private static String actor(String value) {
        return value == null || value.isBlank() ? "console" : value.trim();
    }

    private static String compactUuid() {
        return UUID.randomUUID().toString().replace("-", "");
    }

    public record ResolvedSuite(
            EvaluationSuiteEntity suite,
            List<EvaluationCaseEntity> cases) {
    }

    public record ImportOutcome(String suiteId, boolean created) {
    }
}

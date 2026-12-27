package com.md.agentplatform.server.evaluation;

import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import com.md.agentplatform.model.common.response.PageResult;
import com.md.agentplatform.model.evaluation.EvaluationDimension;
import com.md.agentplatform.model.evaluation.EvaluationRequests;
import com.md.agentplatform.model.evaluation.EvaluationViews;
import com.md.agentplatform.server.common.PageQuery;
import com.md.agentplatform.server.evaluation.entity.EvaluationCaseEntity;
import com.md.agentplatform.server.evaluation.mapper.EvaluationCaseMapper;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.web.server.ResponseStatusException;

import java.util.LinkedHashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/** 评测 Case 的 CRUD 与校验。 */
@Service
public class EvaluationCaseService {

    private final EvaluationCaseMapper mapper;
    private final EvaluationSchemaStore schema;

    public EvaluationCaseService(EvaluationCaseMapper mapper, EvaluationSchemaStore schema) {
        this.mapper = mapper;
        this.schema = schema;
    }

    public PageResult<EvaluationViews.CaseView> list(
            String keyword, String dimension, Integer page, Integer size) {
        schema.ensureSchema();
        PageQuery paging = PageQuery.of(page, size);
        var query = Wrappers.<EvaluationCaseEntity>lambdaQuery();
        if (keyword != null && !keyword.isBlank()) {
            String value = keyword.trim();
            query.and(w -> w.like(EvaluationCaseEntity::getName, value)
                    .or().like(EvaluationCaseEntity::getCaseKey, value));
        }
        if (dimension != null && !dimension.isBlank()) {
            String value = EvaluationDimension.parse(dimension).name();
            query.apply("JSON_CONTAINS(dimensions_json, JSON_QUOTE({0}))", value);
        }
        long total = mapper.selectCount(query);
        query.orderByDesc(EvaluationCaseEntity::getUpdatedAtMs)
                .last("LIMIT " + paging.size() + " OFFSET " + paging.offset());
        List<EvaluationViews.CaseView> items = mapper.selectList(query).stream()
                .map(EvaluationCaseService::view)
                .toList();
        return PageResult.of(items, total, paging.page(), paging.size());
    }

    public EvaluationViews.CaseView get(String caseId) {
        schema.ensureSchema();
        EvaluationCaseEntity row = mapper.selectById(caseId);
        if (row == null) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND, "评测案例不存在: " + caseId);
        }
        return view(row);
    }

    public EvaluationViews.CaseView create(EvaluationRequests.CaseUpsert request) {
        schema.ensureSchema();
        EvaluationCaseEntity row = new EvaluationCaseEntity();
        row.setCaseId("ec-" + compactUuid());
        apply(row, request, true);
        mapper.insert(row);
        return view(row);
    }

    public EvaluationViews.CaseView update(String caseId, EvaluationRequests.CaseUpsert request) {
        schema.ensureSchema();
        EvaluationCaseEntity row = mapper.selectById(caseId);
        if (row == null) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND, "评测案例不存在: " + caseId);
        }
        apply(row, request, false);
        mapper.updateById(row);
        return view(row);
    }

    /** 评测包导入：caseKey 已存在时更新，不存在时新增，重复导入保持幂等。 */
    public ImportOutcome importOrUpdate(EvaluationRequests.CaseUpsert request) {
        schema.ensureSchema();
        String caseKey = trimToNull(request == null ? null : request.caseKey());
        if (caseKey == null) {
            throw new ResponseStatusException(
                    HttpStatus.BAD_REQUEST, "评测包内的案例必须填写 caseKey");
        }
        EvaluationCaseEntity existing = mapper.selectOne(
                Wrappers.<EvaluationCaseEntity>lambdaQuery()
                        .eq(EvaluationCaseEntity::getCaseKey, caseKey));
        if (existing == null) {
            return new ImportOutcome(create(request).caseId(), true);
        }
        return new ImportOutcome(update(existing.getCaseId(), request).caseId(), false);
    }

    public void delete(String caseId) {
        schema.ensureSchema();
        if (mapper.deleteById(caseId) == 0) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND, "评测案例不存在: " + caseId);
        }
    }

    public List<EvaluationCaseEntity> entities(List<String> caseIds) {
        schema.ensureSchema();
        if (caseIds == null || caseIds.isEmpty()) {
            return mapper.selectList(Wrappers.<EvaluationCaseEntity>lambdaQuery()
                    .eq(EvaluationCaseEntity::getEnabled, true)
                    .orderByAsc(EvaluationCaseEntity::getUpdatedAtMs));
        }
        List<EvaluationCaseEntity> rows = mapper.selectBatchIds(caseIds);
        Map<String, EvaluationCaseEntity> byId = rows.stream()
                .collect(java.util.stream.Collectors.toMap(
                        EvaluationCaseEntity::getCaseId, item -> item));
        return caseIds.stream().map(byId::get).filter(java.util.Objects::nonNull).toList();
    }

    private static void apply(
            EvaluationCaseEntity row,
            EvaluationRequests.CaseUpsert request,
            boolean creating) {
        if (request == null) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "案例内容不能为空");
        }
        String name = trimToNull(request.name());
        if (name == null) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "案例名称不能为空");
        }
        String caseKey = trimToNull(request.caseKey());
        if (creating && caseKey == null) {
            caseKey = "case-" + compactUuid();
        }
        if (caseKey != null) {
            row.setCaseKey(caseKey);
        }
        row.setName(name);
        if (request.dimensions() == null || request.dimensions().isEmpty()) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "至少选择一个评测维度");
        }
        LinkedHashSet<String> dimensions = new LinkedHashSet<>();
        request.dimensions().stream()
                .map(EvaluationDimension::parse)
                .map(Enum::name)
                .forEach(dimensions::add);
        validateDimensionCombination(dimensions.stream()
                .map(EvaluationDimension::parse).toList());
        row.setPrimaryDimension(dimensions.iterator().next());
        row.setDimensions(List.copyOf(dimensions));
        row.setInput(request.input() == null ? Map.of() : new LinkedHashMap<>(request.input()));
        row.setTarget(request.target() == null ? Map.of() : new LinkedHashMap<>(request.target()));
        row.setExpected(request.expected() == null
                ? Map.of() : new LinkedHashMap<>(request.expected()));
        row.setChecks(request.checks() == null ? List.of() : List.copyOf(request.checks()));
        row.setTags(request.tags() == null ? List.of() : List.copyOf(request.tags()));
        row.setEnabled(request.enabled() == null || request.enabled());
        long now = System.currentTimeMillis();
        if (creating) {
            row.setCreatedAtMs(now);
        }
        row.setUpdatedAtMs(now);
    }

    private static EvaluationViews.CaseView view(EvaluationCaseEntity row) {
        return new EvaluationViews.CaseView(
                row.getCaseId(),
                row.getCaseKey(),
                row.getName(),
                safe(row.getDimensions()),
                safe(row.getInput()),
                safe(row.getTarget()),
                safe(row.getExpected()),
                safe(row.getChecks()),
                safe(row.getTags()),
                Boolean.TRUE.equals(row.getEnabled()),
                row.getCreatedAtMs() == null ? 0 : row.getCreatedAtMs(),
                row.getUpdatedAtMs() == null ? 0 : row.getUpdatedAtMs());
    }

    private static String trimToNull(String value) {
        return value == null || value.isBlank() ? null : value.trim();
    }

    private static String compactUuid() {
        return UUID.randomUUID().toString().replace("-", "");
    }

    public record ImportOutcome(String caseId, boolean created) {
    }

    private static void validateDimensionCombination(
            List<EvaluationDimension> dimensions) {
        java.util.Set<com.md.agentplatform.model.evaluation.EvaluationTargetType> common =
                new java.util.LinkedHashSet<>(
                        com.md.agentplatform.model.evaluation.EvaluationTargetType
                                .allowedFor(dimensions.getFirst()));
        for (EvaluationDimension dimension : dimensions) {
            common.retainAll(
                    com.md.agentplatform.model.evaluation.EvaluationTargetType
                            .allowedFor(dimension));
        }
        if (common.isEmpty()) {
            throw new ResponseStatusException(
                    HttpStatus.BAD_REQUEST,
                    "所选维度没有共同可用的执行目标类型: " + dimensions);
        }
        boolean modelRag = dimensions.contains(EvaluationDimension.RAG_MODEL);
        boolean agentRag = dimensions.contains(EvaluationDimension.RAG_AGENT)
                || dimensions.contains(EvaluationDimension.RAG_AGENTIC);
        if (modelRag && agentRag) {
            throw new ResponseStatusException(
                    HttpStatus.BAD_REQUEST,
                    "RAG MODEL 和 RAG AGENT 维度不能放在同一案例中");
        }
    }

    private static <T> List<T> safe(List<T> value) {
        return value == null ? List.of() : List.copyOf(value);
    }

    private static Map<String, Object> safe(Map<String, Object> value) {
        return value == null ? Map.of() : new LinkedHashMap<>(value);
    }
}

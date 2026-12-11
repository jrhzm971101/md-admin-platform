package com.md.agentplatform.server.evaluation;

import com.md.agentplatform.model.evaluation.EvaluationDimension;
import com.md.agentplatform.model.evaluation.EvaluationTarget;
import com.md.agentplatform.model.evaluation.EvaluationTargetType;
import com.md.agentplatform.server.controlplane.store.ControlPlaneStore;
import org.springframework.stereotype.Component;

import java.util.Map;
import java.util.List;

/**
 * 目标规范化与兼容层。
 *
 * <p>目标必须显式写 {@code type}。所有执行器、权限检查和证据记录都必须使用
 * 本类规范化后的目标，不根据 agentId/modelRef 猜测执行方式。
 */
@Component
public class EvaluationTargetResolver {

    private final ControlPlaneStore controlPlane;

    public EvaluationTargetResolver(ControlPlaneStore controlPlane) {
        this.controlPlane = controlPlane;
    }

    public EvaluationTarget normalize(
            Map<String, Object> raw,
            EvaluationDimension dimension) {
        return normalize(raw, List.of(dimension));
    }

    public EvaluationTarget normalize(
            Map<String, Object> raw,
            List<EvaluationDimension> dimensions) {
        if (dimensions == null || dimensions.isEmpty()) {
            throw new IllegalArgumentException("至少选择一个评测维度");
        }
        Map<String, Object> target = raw == null ? Map.of() : raw;
        EvaluationTargetType type = EvaluationTargetType.parse(text(target.get("type")));
        var common = commonTargetTypes(dimensions);
        if (!common.contains(type)) {
            throw new IllegalArgumentException(
                    "所选维度 " + dimensions + " 不允许使用目标类型 " + type
                            + "，可选: " + common);
        }

        return switch (type) {
            case AGENT -> new EvaluationTarget(
                    type,
                    agent(target, false),
                    null,
                    null,
                    null,
                    null,
                    bool(target.get("waitForSubagents"), true),
                    subagentWaitMs(target.get("subagentWaitMs")));
            case HARNESS_AGENT -> new EvaluationTarget(
                    type,
                    agent(target, true),
                    null,
                    null,
                    null,
                    null,
                    bool(target.get("waitForSubagents"), true),
                    subagentWaitMs(target.get("subagentWaitMs")));
            case MODEL -> new EvaluationTarget(
                    type, null, required(target, "modelRef"), null, null, null, null, null);
            case WORKFLOW -> new EvaluationTarget(
                    type, null, null, required(target, "workflowKey"), null, null, null, null);
            case RAG -> rag(target, dimensions);
        };
    }

    public static boolean requiresAgent(EvaluationTarget target) {
        return target.type() == EvaluationTargetType.AGENT
                || target.type() == EvaluationTargetType.HARNESS_AGENT
                || target.type() == EvaluationTargetType.RAG
                && "AGENT".equals(target.mode());
    }

    public static boolean requiresModel(EvaluationTarget target) {
        return target.type() == EvaluationTargetType.MODEL
                || target.type() == EvaluationTargetType.RAG
                && "MODEL".equals(target.mode());
    }

    private static EvaluationTarget rag(
            Map<String, Object> target,
            List<EvaluationDimension> dimensions) {
        String mode = required(target, "mode");
        mode = mode.toUpperCase(java.util.Locale.ROOT);
        if (!"MODEL".equals(mode) && !"AGENT".equals(mode)) {
            throw new IllegalArgumentException("RAG 目标 mode 只能是 MODEL 或 AGENT");
        }
        boolean modelRag = dimensions.contains(EvaluationDimension.RAG_MODEL);
        boolean agentRag = dimensions.contains(EvaluationDimension.RAG_AGENT)
                || dimensions.contains(EvaluationDimension.RAG_AGENTIC);
        if (modelRag && agentRag) {
            throw new IllegalArgumentException(
                    "RAG MODEL 和 RAG AGENT 维度不能组合在同一评测目标中");
        }
        if (modelRag && !"MODEL".equals(mode)) {
            throw new IllegalArgumentException("RAG_MODEL 维度只能使用 RAG MODEL 模式");
        }
        if (agentRag && !"AGENT".equals(mode)) {
            throw new IllegalArgumentException(
                    "RAG AGENT / AGENTIC 维度只能使用 RAG AGENT 模式");
        }
        String agentId = "AGENT".equals(mode) ? required(target, "agentId") : null;
        String modelRef = "MODEL".equals(mode) ? required(target, "modelRef") : null;
        return new EvaluationTarget(
                EvaluationTargetType.RAG,
                agentId,
                modelRef,
                null,
                mode,
                limit(target.get("limit")),
                null,
                null);
    }

    private static String required(Map<String, Object> target, String key) {
        String value = text(target.get(key));
        if (value == null) {
            throw new IllegalArgumentException("评测目标缺少 " + key);
        }
        return value;
    }

    private static java.util.Set<EvaluationTargetType> commonTargetTypes(
            List<EvaluationDimension> dimensions) {
        java.util.Set<EvaluationTargetType> common =
                new java.util.LinkedHashSet<>(
                        EvaluationTargetType.allowedFor(dimensions.getFirst()));
        for (EvaluationDimension dimension : dimensions) {
            common.retainAll(EvaluationTargetType.allowedFor(dimension));
        }
        if (common.isEmpty()) {
            throw new IllegalArgumentException(
                    "所选维度没有共同可用的执行目标类型: " + dimensions);
        }
        return common;
    }

    private String agent(Map<String, Object> target, boolean harness) {
        String agentId = required(target, "agentId");
        var row = controlPlane.findAgent(agentId);
        if (row == null) {
            throw new IllegalArgumentException("Agent 不存在: " + agentId);
        }
        boolean actualHarness = "HARNESS".equalsIgnoreCase(row.getAgentType());
        if (harness != actualHarness) {
            throw new IllegalArgumentException(
                    harness
                            ? "HARNESS_AGENT 目标只能选择 HARNESS Agent: " + agentId
                            : "AGENT 目标只能选择 REACT Agent，请改用 HARNESS_AGENT: " + agentId);
        }
        return agentId;
    }

    private static Integer limit(Object raw) {
        if (raw instanceof Number number && number.intValue() > 0) {
            return Math.min(20, number.intValue());
        }
        try {
            int parsed = Integer.parseInt(String.valueOf(raw));
            return Math.max(1, Math.min(20, parsed));
        } catch (Exception e) {
            return 8;
        }
    }

    private static Boolean bool(Object raw, boolean fallback) {
        if (raw instanceof Boolean value) {
            return value;
        }
        return raw == null ? fallback : Boolean.parseBoolean(String.valueOf(raw));
    }

    private static Integer subagentWaitMs(Object raw) {
        if (raw instanceof Number number && number.intValue() > 0) {
            return Math.min(1_800_000, number.intValue());
        }
        try {
            int parsed = Integer.parseInt(String.valueOf(raw));
            return Math.max(1_000, Math.min(1_800_000, parsed));
        } catch (Exception e) {
            return 300_000;
        }
    }

    private static String text(Object value) {
        return value == null || String.valueOf(value).isBlank()
                ? null : String.valueOf(value).trim();
    }
}

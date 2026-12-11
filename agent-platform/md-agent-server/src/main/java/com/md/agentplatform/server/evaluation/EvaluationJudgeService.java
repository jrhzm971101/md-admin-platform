package com.md.agentplatform.server.evaluation;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.md.agentplatform.model.evaluation.EvaluationCheck;
import com.md.agentplatform.server.evaluation.entity.EvaluationCaseEntity;
import com.md.agentplatform.server.model.DbModelFactory;
import io.agentscope.core.message.Msg;
import io.agentscope.core.message.MsgRole;
import io.agentscope.core.message.TextBlock;
import io.agentscope.core.model.GenerateOptions;
import io.agentscope.core.model.Model;
import org.springframework.stereotype.Component;

import java.time.Duration;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Optional;

/**
 * LLM 影子判官。
 *
 * <p>只对显式配置 LLM_RUBRIC 的 Case 执行，结果单独保存，不参与确定性规则通过率，
 * 避免尚未人工校准的模型判断直接阻断发布。
 */
@Component
public class EvaluationJudgeService {

    private static final String SYSTEM_PROMPT = """
            你是企业 AI 质量评测员。严格依据给定题目、参考答案和证据评分。
            只输出一个 JSON 对象，不要输出 Markdown：
            {"passed":true|false,"score":0到100的整数,"reason":"一句话原因","evidence":["关键证据"]}
            没有足够依据时必须保守判断，不能猜测。
            """;

    private final DbModelFactory modelFactory;
    private final ObjectMapper objectMapper;

    public EvaluationJudgeService(DbModelFactory modelFactory, ObjectMapper objectMapper) {
        this.modelFactory = modelFactory;
        this.objectMapper = objectMapper;
    }

    public Optional<Map<String, Object>> judge(
            EvaluationCaseEntity item,
            EvaluationExecutionEvidence evidence,
            String modelRef) {
        EvaluationCheck rubric = (item.getChecks() == null ? java.util.List.<EvaluationCheck>of()
                : item.getChecks()).stream()
                .filter(check -> check != null
                        && "LLM_RUBRIC".equalsIgnoreCase(check.type()))
                .findFirst()
                .orElse(null);
        if (rubric == null || modelRef == null || modelRef.isBlank()) {
            return Optional.empty();
        }

        String prompt = prompt(item, evidence, rubric);
        Model model = modelFactory.resolve(modelRef.trim());
        StringBuilder text = new StringBuilder();
        model.stream(
                        java.util.List.of(
                                Msg.builder().role(MsgRole.SYSTEM)
                                        .textContent(SYSTEM_PROMPT).build(),
                                Msg.builder().role(MsgRole.USER)
                                        .textContent(prompt).build()),
                        java.util.List.of(),
                        GenerateOptions.builder().build())
                .doOnNext(response -> {
                    if (response.getContent() != null) {
                        response.getContent().forEach(block -> {
                            if (block instanceof TextBlock value && value.getText() != null) {
                                text.append(value.getText());
                            }
                        });
                    }
                })
                .blockLast(Duration.ofMinutes(2));

        String raw = text.toString().trim();
        if (raw.isEmpty()) {
            return Optional.of(Map.of(
                    "modelRef", modelRef,
                    "error", "判官模型没有返回内容"));
        }
        try {
            @SuppressWarnings("unchecked")
            Map<String, Object> parsed = objectMapper.readValue(stripFence(raw), Map.class);
            LinkedHashMap<String, Object> result = new LinkedHashMap<>(parsed);
            result.put("modelRef", modelRef);
            result.put("shadow", true);
            return Optional.of(result);
        } catch (Exception e) {
            LinkedHashMap<String, Object> result = new LinkedHashMap<>();
            result.put("modelRef", modelRef);
            result.put("shadow", true);
            result.put("error", "判官输出不是有效 JSON");
            result.put("rawAnswer", raw);
            return Optional.of(result);
        }
    }

    private String prompt(
            EvaluationCaseEntity item,
            EvaluationExecutionEvidence evidence,
            EvaluationCheck rubric) {
        Map<String, Object> config = rubric.config() == null ? Map.of() : rubric.config();
        Object value = config.get("rubric");
        if (value == null) {
            value = config.get("criteria");
        }
        return """
                评测维度：%s
                评测规则：%s
                Case 输入：%s
                预期信息：%s
                实际回答：%s
                工具证据：%s
                检索引用：%s
                """.formatted(
                item.getDimensions() == null
                        ? item.getPrimaryDimension() : String.join(",", item.getDimensions()),
                value == null ? "判断答案是否正确、完整，并且有证据支持" : value,
                json(item.getInput()),
                json(item.getExpected()),
                evidence.answer(),
                json(evidence.tools()),
                json(evidence.sources()));
    }

    private String json(Object value) {
        try {
            return objectMapper.writeValueAsString(value);
        } catch (Exception e) {
            return String.valueOf(value);
        }
    }

    private static String stripFence(String raw) {
        String value = raw.trim();
        if (value.startsWith("```")) {
            int firstLine = value.indexOf('\n');
            int lastFence = value.lastIndexOf("```");
            if (firstLine >= 0 && lastFence > firstLine) {
                return value.substring(firstLine + 1, lastFence).trim();
            }
        }
        return value;
    }
}

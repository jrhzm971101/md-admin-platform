package com.md.agentplatform.server.evaluation.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableField;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import com.baomidou.mybatisplus.extension.handlers.JacksonTypeHandler;
import lombok.Getter;
import lombok.Setter;

import java.util.List;
import java.util.Map;

@Getter
@Setter
@TableName(value = "md_eval_result", autoResultMap = true)
public class EvaluationResultEntity {

    @TableId(value = "id", type = IdType.AUTO)
    private Long id;
    private String evalRunId;
    private String caseId;
    private String caseKey;
    private String caseName;
    private String dimension;
    private String status;
    private Boolean passed;
    private String traceRunId;
    private String ragQueryId;
    private String answer;

    @TableField(value = "evidence_json", typeHandler = JacksonTypeHandler.class)
    private Map<String, Object> evidence;

    @TableField(value = "checks_json", typeHandler = JacksonTypeHandler.class)
    private List<Map<String, Object>> checks;

    @TableField(value = "judge_json", typeHandler = JacksonTypeHandler.class)
    private Map<String, Object> judge;

    private Long elapsedMs;
    private Long retrievalElapsedMs;
    private Long generationElapsedMs;
    private Integer inputTokens;
    private Integer outputTokens;
    private String errorMessage;
    private Long createdAtMs;
}

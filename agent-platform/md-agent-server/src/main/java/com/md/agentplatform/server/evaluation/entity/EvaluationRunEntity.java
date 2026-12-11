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
@TableName(value = "md_eval_run", autoResultMap = true)
public class EvaluationRunEntity {

    @TableId(value = "eval_run_id", type = IdType.INPUT)
    private String evalRunId;
    private String name;
    private String status;

    @TableField(value = "case_ids_json", typeHandler = JacksonTypeHandler.class)
    private List<String> caseIds;

    private Integer totalCases;
    private Integer passedCases;
    private Integer failedCases;

    @TableField(value = "target_json", typeHandler = JacksonTypeHandler.class)
    private Map<String, Object> target;

    private String judgeModelRef;
    private String baselineRunId;
    private Long startedAtMs;
    private Long endedAtMs;
    private String errorMessage;
    private String createdBy;
    private String createdUserId;
}

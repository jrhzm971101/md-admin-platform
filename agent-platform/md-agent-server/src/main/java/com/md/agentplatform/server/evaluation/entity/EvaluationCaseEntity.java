package com.md.agentplatform.server.evaluation.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableField;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import com.baomidou.mybatisplus.extension.handlers.JacksonTypeHandler;
import com.md.agentplatform.model.evaluation.EvaluationCheck;
import lombok.Getter;
import lombok.Setter;

import java.util.List;
import java.util.Map;

@Getter
@Setter
@TableName(value = "md_eval_case", autoResultMap = true)
public class EvaluationCaseEntity {

    @TableId(value = "case_id", type = IdType.INPUT)
    private String caseId;
    private String caseKey;
    private String name;
    private String primaryDimension;

    @TableField(value = "dimensions_json", typeHandler = JacksonTypeHandler.class)
    private List<String> dimensions;

    @TableField(value = "input_json", typeHandler = JacksonTypeHandler.class)
    private Map<String, Object> input;

    @TableField(value = "target_json", typeHandler = JacksonTypeHandler.class)
    private Map<String, Object> target;

    @TableField(value = "expected_json", typeHandler = JacksonTypeHandler.class)
    private Map<String, Object> expected;

    @TableField(value = "checks_json", typeHandler = JacksonTypeHandler.class)
    private List<EvaluationCheck> checks;

    @TableField(value = "tags_json", typeHandler = JacksonTypeHandler.class)
    private List<String> tags;

    private Boolean enabled;
    private Long createdAtMs;
    private Long updatedAtMs;
}

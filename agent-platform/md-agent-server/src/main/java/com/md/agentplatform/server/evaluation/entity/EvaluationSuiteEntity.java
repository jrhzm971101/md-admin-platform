package com.md.agentplatform.server.evaluation.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Getter;
import lombok.Setter;

@Getter
@Setter
@TableName("md_eval_suite")
public class EvaluationSuiteEntity {

    @TableId(value = "suite_id", type = IdType.INPUT)
    private String suiteId;
    private String suiteKey;
    private String name;
    private String description;
    private Integer version;
    private Boolean enabled;
    private Long createdAtMs;
    private Long updatedAtMs;
    private String createdBy;
    private String updatedBy;
}

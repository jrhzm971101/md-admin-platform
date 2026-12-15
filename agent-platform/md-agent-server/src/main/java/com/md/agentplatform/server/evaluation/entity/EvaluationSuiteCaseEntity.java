package com.md.agentplatform.server.evaluation.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Getter;
import lombok.Setter;

@Getter
@Setter
@TableName("md_eval_suite_case")
public class EvaluationSuiteCaseEntity {

    @TableId(value = "id", type = IdType.AUTO)
    private Long id;
    private String suiteId;
    private String caseId;
    private Integer sortOrder;
}

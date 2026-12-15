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
@TableName(value = "md_eval_suite_run", autoResultMap = true)
public class EvaluationSuiteRunEntity {

    @TableId(value = "id", type = IdType.AUTO)
    private Long id;
    private String evalRunId;
    private String suiteId;
    private String suiteKey;
    private String suiteName;
    private Integer suiteVersion;

    @TableField(value = "cases_snapshot_json", typeHandler = JacksonTypeHandler.class)
    private List<Map<String, Object>> casesSnapshot;

    private Long createdAtMs;
}

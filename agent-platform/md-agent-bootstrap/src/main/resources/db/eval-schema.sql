-- 轻量评测模块：统一承载 Agent Prompt/Tool/Skill/长任务和 RAG 案例。
-- 脚本可重复执行；业务数据只追加或更新状态，不做跨表外键。

CREATE TABLE IF NOT EXISTS `md_eval_case`
(
    `case_id`           VARCHAR(64)  NOT NULL COMMENT '内部主键',
    `case_key`          VARCHAR(128) NOT NULL COMMENT '稳定的业务键',
    `name`              VARCHAR(255) NOT NULL COMMENT '展示名',
    `primary_dimension` VARCHAR(32)  NOT NULL COMMENT 'PROMPT | TOOL | SKILL | LONG_TASK | RAG_MODEL | RAG_AGENT | RAG_AGENTIC',
    `dimensions_json`   JSON         NOT NULL COMMENT '关联的评测维度',
    `input_json`        JSON         NOT NULL COMMENT '问题、消息或任务输入',
    `target_json`       JSON                  DEFAULT NULL COMMENT 'Case 默认目标，可被 Run 覆盖',
    `expected_json`     JSON                  DEFAULT NULL COMMENT '预期答案、工具、文档、检查点',
    `checks_json`       JSON         NOT NULL COMMENT '检查规则',
    `tags_json`         JSON         NOT NULL COMMENT '筛选标签',
    `enabled`           TINYINT(1)   NOT NULL DEFAULT 1,
    `created_at_ms`     BIGINT       NOT NULL,
    `updated_at_ms`     BIGINT       NOT NULL,
    PRIMARY KEY (`case_id`),
    UNIQUE KEY `uk_eval_case_key` (`case_key`),
    KEY `idx_eval_case_dimension` (`primary_dimension`, `enabled`, `updated_at_ms`)
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4 COMMENT = '评测案例';

CREATE TABLE IF NOT EXISTS `md_eval_run`
(
    `eval_run_id`      VARCHAR(64)  NOT NULL,
    `name`             VARCHAR(255) NOT NULL,
    `status`           VARCHAR(24)  NOT NULL COMMENT 'PENDING | RUNNING | SUCCEEDED | FAILED | CANCELLED',
    `case_ids_json`    JSON         NOT NULL COMMENT '本次运行的 Case 清单',
    `total_cases`      INT          NOT NULL DEFAULT 0,
    `passed_cases`     INT          NOT NULL DEFAULT 0,
    `failed_cases`     INT          NOT NULL DEFAULT 0,
    `target_json`      JSON                  DEFAULT NULL COMMENT 'Run 级目标快照',
    `judge_model_ref`  VARCHAR(128)          DEFAULT NULL COMMENT 'LLM 影子判官模型；为空不执行',
    `baseline_run_id`  VARCHAR(64)           DEFAULT NULL,
    `started_at_ms`    BIGINT       NOT NULL,
    `ended_at_ms`      BIGINT                DEFAULT NULL,
    `error_message`    TEXT                  DEFAULT NULL,
    `created_by`       VARCHAR(128) NOT NULL,
    `created_user_id`  VARCHAR(128) NOT NULL COMMENT '用于 RAG 检索权限过滤的登录用户 ID',
    PRIMARY KEY (`eval_run_id`),
    KEY `idx_eval_run_status` (`status`, `started_at_ms`),
    KEY `idx_eval_run_time` (`started_at_ms`)
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4 COMMENT = '评测运行';

CREATE TABLE IF NOT EXISTS `md_eval_result`
(
    `id`                     BIGINT       NOT NULL AUTO_INCREMENT,
    `eval_run_id`            VARCHAR(64)  NOT NULL,
    `case_id`                VARCHAR(64)  NOT NULL,
    `case_key`               VARCHAR(128) NOT NULL,
    `case_name`              VARCHAR(255) NOT NULL,
    `dimension`              VARCHAR(32)  NOT NULL,
    `status`                 VARCHAR(24)  NOT NULL COMMENT 'SUCCEEDED | FAILED | CANCELLED',
    `passed`                 TINYINT(1)   NOT NULL DEFAULT 0,
    `trace_run_id`           VARCHAR(255)          DEFAULT NULL,
    `rag_query_id`           VARCHAR(64)           DEFAULT NULL,
    `answer`                 LONGTEXT              DEFAULT NULL,
    `evidence_json`          JSON                  DEFAULT NULL,
    `checks_json`            JSON                  DEFAULT NULL,
    `judge_json`             JSON                  DEFAULT NULL,
    `elapsed_ms`             BIGINT       NOT NULL DEFAULT 0,
    `retrieval_elapsed_ms`   BIGINT       NOT NULL DEFAULT 0,
    `generation_elapsed_ms`  BIGINT       NOT NULL DEFAULT 0,
    `input_tokens`           INT          NOT NULL DEFAULT 0,
    `output_tokens`          INT          NOT NULL DEFAULT 0,
    `error_message`          TEXT                  DEFAULT NULL,
    `created_at_ms`          BIGINT       NOT NULL,
    PRIMARY KEY (`id`),
    UNIQUE KEY `uk_eval_result_case` (`eval_run_id`, `case_id`),
    KEY `idx_eval_result_dimension` (`eval_run_id`, `dimension`),
    KEY `idx_eval_result_trace` (`trace_run_id`),
    KEY `idx_eval_result_query` (`rag_query_id`)
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4 COMMENT = '评测结果';

-- 运营用量、模型配额与平台审计
SET NAMES utf8mb4;

CREATE TABLE IF NOT EXISTS `md_model_call_fact`
(
    `id`                    BIGINT       NOT NULL AUTO_INCREMENT,
    `call_id`               VARCHAR(128) NOT NULL,
    `request_id`            VARCHAR(128)          DEFAULT NULL,
    `trace_id`              VARCHAR(128)          DEFAULT NULL,
    `run_id`                VARCHAR(128)          DEFAULT NULL,
    `parent_run_id`         VARCHAR(128)          DEFAULT NULL,
    `occurred_at_ms`        BIGINT       NOT NULL,
    `provider`              VARCHAR(64)           DEFAULT NULL,
    `model_key`             VARCHAR(128)          DEFAULT NULL,
    `model_name`            VARCHAR(255)          DEFAULT NULL,
    `operation_type`        VARCHAR(32)  NOT NULL DEFAULT 'CHAT',
    `agent_name`            VARCHAR(255)          DEFAULT NULL,
    `user_id`               VARCHAR(255)          DEFAULT NULL,
    `source`                VARCHAR(32)           DEFAULT NULL,
    `input_tokens`          INT          NOT NULL DEFAULT 0,
    `cached_tokens`         INT          NOT NULL DEFAULT 0,
    `cache_creation_tokens` INT          NOT NULL DEFAULT 0,
    `output_tokens`         INT          NOT NULL DEFAULT 0,
    `reasoning_tokens`      INT          NOT NULL DEFAULT 0,
    `tool_prompt_tokens`    INT          NOT NULL DEFAULT 0,
    `total_tokens`          INT          NOT NULL DEFAULT 0,
    `latency_ms`            BIGINT       NOT NULL DEFAULT 0,
    `upstream_duration_ms`  BIGINT       NOT NULL DEFAULT 0,
    `status`                VARCHAR(16)  NOT NULL,
    `error_code`            VARCHAR(64)           DEFAULT NULL,
    PRIMARY KEY (`id`),
    UNIQUE KEY `uk_model_call_id` (`call_id`),
    KEY `idx_model_call_time` (`occurred_at_ms`),
    KEY `idx_model_call_model_time` (`model_key`, `occurred_at_ms`),
    KEY `idx_model_call_provider_time` (`provider`, `occurred_at_ms`),
    KEY `idx_model_call_agent_time` (`agent_name`, `occurred_at_ms`),
    KEY `idx_model_call_user_time` (`user_id`, `occurred_at_ms`),
    KEY `idx_model_call_source_time` (`source`, `occurred_at_ms`),
    KEY `idx_model_call_run` (`run_id`)
) ENGINE = InnoDB
  DEFAULT CHARSET = utf8mb4 COMMENT ='模型调用事实：一次真实模型请求一行';

CREATE TABLE IF NOT EXISTS `md_tool_call_fact`
(
    `id`             BIGINT       NOT NULL AUTO_INCREMENT,
    `call_id`        VARCHAR(128)          DEFAULT NULL,
    `request_id`     VARCHAR(128)          DEFAULT NULL,
    `trace_id`       VARCHAR(128)          DEFAULT NULL,
    `run_id`         VARCHAR(128)          DEFAULT NULL,
    `agent_name`     VARCHAR(255)          DEFAULT NULL,
    `user_id`        VARCHAR(255)          DEFAULT NULL,
    `source`         VARCHAR(32)           DEFAULT NULL,
    `tool_name`      VARCHAR(255)          DEFAULT NULL,
    `tool_category`  VARCHAR(32)  NOT NULL DEFAULT 'LOCAL',
    `resource_name`  VARCHAR(255)          DEFAULT NULL,
    `duration_ms`    BIGINT       NOT NULL DEFAULT 0,
    `status`         VARCHAR(24)  NOT NULL,
    `error_code`     VARCHAR(64)           DEFAULT NULL,
    `occurred_at_ms` BIGINT       NOT NULL,
    PRIMARY KEY (`id`),
    KEY `idx_tool_fact_time` (`occurred_at_ms`),
    KEY `idx_tool_fact_tool_time` (`tool_name`, `occurred_at_ms`),
    KEY `idx_tool_fact_category_time` (`tool_category`, `occurred_at_ms`),
    KEY `idx_tool_fact_agent_time` (`agent_name`, `occurred_at_ms`),
    KEY `idx_tool_fact_resource` (`resource_name`, `occurred_at_ms`),
    KEY `idx_tool_fact_run` (`run_id`)
) ENGINE = InnoDB
  DEFAULT CHARSET = utf8mb4 COMMENT ='工具、Skill、MCP 运行时使用事实';

CREATE TABLE IF NOT EXISTS `md_audit_log`
(
    `event_id`       VARCHAR(64)  NOT NULL,
    `request_id`     VARCHAR(128)          DEFAULT NULL,
    `trace_id`       VARCHAR(128)          DEFAULT NULL,
    `actor`          VARCHAR(128) NOT NULL,
    `resource_type`  VARCHAR(64)  NOT NULL,
    `resource_key`   VARCHAR(255)          DEFAULT NULL,
    `action`         VARCHAR(32)  NOT NULL,
    `http_method`    VARCHAR(16)  NOT NULL,
    `path`           VARCHAR(1024) NOT NULL,
    `status`         VARCHAR(16)  NOT NULL,
    `http_status`    INT                   DEFAULT NULL,
    `duration_ms`    BIGINT       NOT NULL DEFAULT 0,
    `client_ip`      VARCHAR(64)           DEFAULT NULL,
    `detail`         VARCHAR(1024)         DEFAULT NULL,
    `occurred_at_ms` BIGINT       NOT NULL,
    PRIMARY KEY (`event_id`),
    KEY `idx_audit_time` (`occurred_at_ms`),
    KEY `idx_audit_actor_time` (`actor`, `occurred_at_ms`),
    KEY `idx_audit_resource_time` (`resource_type`, `occurred_at_ms`),
    KEY `idx_audit_status_time` (`status`, `occurred_at_ms`)
) ENGINE = InnoDB
  DEFAULT CHARSET = utf8mb4 COMMENT ='平台控制面操作审计';

CREATE TABLE IF NOT EXISTS `md_model_quota`
(
    `model_key`                      VARCHAR(128) NOT NULL,
    `quota_group`                    VARCHAR(128)          DEFAULT NULL,
    `rpm_limit`                      BIGINT                DEFAULT NULL,
    `tpm_limit`                      BIGINT                DEFAULT NULL,
    `input_price_per_million`        DECIMAL(18, 6)        DEFAULT NULL,
    `output_price_per_million`       DECIMAL(18, 6)        DEFAULT NULL,
    `cached_input_price_per_million` DECIMAL(18, 6)        DEFAULT NULL,
    `currency`                       VARCHAR(16)  NOT NULL DEFAULT 'CNY',
    `warning_percent`                INT          NOT NULL DEFAULT 80,
    `enabled`                        TINYINT(1)   NOT NULL DEFAULT 1,
    `updated_by`                     VARCHAR(128)          DEFAULT NULL,
    `updated_at_ms`                  BIGINT       NOT NULL,
    PRIMARY KEY (`model_key`),
    KEY `idx_model_quota_group` (`quota_group`)
) ENGINE = InnoDB
  DEFAULT CHARSET = utf8mb4 COMMENT ='模型 RPM/TPM 配额、价格与告警阈值';

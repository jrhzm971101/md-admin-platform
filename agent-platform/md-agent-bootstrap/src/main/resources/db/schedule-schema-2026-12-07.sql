-- =====================================================================================
-- 定时任务模块（2026-12-07）
-- =====================================================================================
-- DB 是任务定义唯一事实源；Quartz 持久化 Job/Trigger。
-- 每次触发都由 scheduleKey 回查本表，因此重启后仍执行最新 Agent 配置。

CREATE TABLE IF NOT EXISTS `md_agent_schedule`
(
    `schedule_key`       VARCHAR(64)   NOT NULL,
    `display_name`       VARCHAR(128)  NOT NULL,
    `description`        VARCHAR(512)           DEFAULT NULL,
    `agent_name`         VARCHAR(128)  NOT NULL,
    `prompt_key`         VARCHAR(128)           DEFAULT NULL,
    `task_text`          MEDIUMTEXT             DEFAULT NULL,
    `schedule_mode`      VARCHAR(24)   NOT NULL COMMENT 'CRON | FIXED_RATE | FIXED_DELAY',
    `cron_expression`    VARCHAR(128)           DEFAULT NULL,
    `fixed_rate_ms`      BIGINT                 DEFAULT NULL,
    `fixed_delay_ms`     BIGINT                 DEFAULT NULL,
    `initial_delay_ms`   BIGINT        NOT NULL DEFAULT 0,
    `zone_id`            VARCHAR(64)   NOT NULL DEFAULT 'Asia/Shanghai',
    `misfire_policy`     VARCHAR(24)   NOT NULL DEFAULT 'DO_NOTHING',
    `concurrency_policy` VARCHAR(24)   NOT NULL DEFAULT 'SKIP',
    `session_policy`     VARCHAR(24)   NOT NULL DEFAULT 'SAME_DAY',
    `run_timeout_ms`     BIGINT        NOT NULL DEFAULT 1800000,
    `state`              VARCHAR(24)   NOT NULL DEFAULT 'DISABLED',
    `sync_error`         TEXT                   DEFAULT NULL,
    `next_fire_at_ms`    BIGINT                 DEFAULT NULL,
    `last_run_at_ms`     BIGINT                 DEFAULT NULL,
    `last_run_status`    VARCHAR(32)            DEFAULT NULL,
    `last_schedule_run_id` VARCHAR(64)          DEFAULT NULL,
    `created_by`         VARCHAR(128)           DEFAULT NULL,
    `updated_by`         VARCHAR(128)           DEFAULT NULL,
    `created_at_ms`      BIGINT        NOT NULL,
    `updated_at_ms`      BIGINT        NOT NULL,
    PRIMARY KEY (`schedule_key`),
    KEY `idx_schedule_owner` (`created_by`, `updated_at_ms`),
    KEY `idx_schedule_agent` (`agent_name`, `state`),
    KEY `idx_schedule_next` (`state`, `next_fire_at_ms`)
) ENGINE = InnoDB
  DEFAULT CHARSET = utf8mb4 COMMENT ='Agent 定时任务定义';

CREATE TABLE IF NOT EXISTS `md_agent_schedule_run`
(
    `schedule_run_id`      VARCHAR(64)  NOT NULL,
    `schedule_key`         VARCHAR(64)  NOT NULL,
    `agent_name`           VARCHAR(128) NOT NULL,
    `trace_run_id`         VARCHAR(128)          DEFAULT NULL,
    `trigger_type`         VARCHAR(24)  NOT NULL COMMENT 'SCHEDULED | MANUAL',
    `scheduled_fire_at_ms` BIGINT       NOT NULL,
    `started_at_ms`        BIGINT       NOT NULL,
    `ended_at_ms`          BIGINT                DEFAULT NULL,
    `duration_ms`          BIGINT                DEFAULT NULL,
    `status`               VARCHAR(24)  NOT NULL,
    `user_id`              VARCHAR(255)          DEFAULT NULL,
    `session_id`           VARCHAR(255)          DEFAULT NULL,
    `error_code`           VARCHAR(64)           DEFAULT NULL,
    `error_message`        TEXT                  DEFAULT NULL,
    `output_preview`       MEDIUMTEXT            DEFAULT NULL,
    `active_lock_key`      VARCHAR(64)           DEFAULT NULL COMMENT 'SKIP 并发策略的活跃唯一键',
    `created_at_ms`        BIGINT       NOT NULL,
    PRIMARY KEY (`schedule_run_id`),
    UNIQUE KEY `uk_schedule_active_lock` (`active_lock_key`),
    KEY `idx_schedule_run_key_created` (`schedule_key`, `created_at_ms`),
    KEY `idx_schedule_run_status` (`status`, `created_at_ms`),
    KEY `idx_schedule_run_trace` (`trace_run_id`)
) ENGINE = InnoDB
  DEFAULT CHARSET = utf8mb4 COMMENT ='Agent 定时任务运行记录';

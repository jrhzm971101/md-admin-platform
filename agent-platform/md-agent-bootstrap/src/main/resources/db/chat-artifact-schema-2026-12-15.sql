-- =====================================================================================
-- 对话直接输出文件（Chat Output Artifacts）—— 2026-12-15
-- =====================================================================================
-- 执行顺序：先执行本脚本，再启动包含 Artifact 工具的新版本。
-- 文件正文在 TOS；本脚本只新增元数据、配额、Turn 消息绑定。
-- 设计文档：docs/agent/design/chat-output-artifacts.md
-- =====================================================================================

-- 已有确认工单表补稳定 Turn。MySQL 8 不支持 ADD COLUMN IF NOT EXISTS，
-- 通过 information_schema 生成条件 DDL，脚本可重复执行。
SET @artifact_turn_column = (
    SELECT COUNT(*)
    FROM information_schema.columns
    WHERE table_schema = DATABASE()
      AND table_name = 'md_agent_confirmation'
      AND column_name = 'turn_id'
);
SET @artifact_turn_ddl = IF(
    @artifact_turn_column = 0,
    'ALTER TABLE `md_agent_confirmation` ADD COLUMN `turn_id` VARCHAR(160) NULL COMMENT ''稳定 Assistant Turn；旧工单为空'' AFTER `run_id`',
    'SELECT 1'
);
PREPARE artifact_turn_stmt FROM @artifact_turn_ddl;
EXECUTE artifact_turn_stmt;
DEALLOCATE PREPARE artifact_turn_stmt;

UPDATE `md_agent_confirmation`
SET `turn_id` = CONCAT('turn-', `run_id`)
WHERE `turn_id` IS NULL OR `turn_id` = '';

CREATE TABLE IF NOT EXISTS `md_chat_turn_message`
(
    `turn_id`      VARCHAR(160) NOT NULL COMMENT '稳定 Assistant Turn',
    `message_id`   VARCHAR(160) NOT NULL COMMENT '状态存储中的不可变消息 id',
    `run_id`       VARCHAR(128) NOT NULL COMMENT '写入该绑定的执行',
    `message_role` VARCHAR(16)  NOT NULL COMMENT 'USER | ASSISTANT',
    `created_at_ms` BIGINT      NOT NULL,
    PRIMARY KEY (`turn_id`, `message_id`),
    UNIQUE KEY `uk_turn_message_id` (`message_id`),
    KEY `idx_turn_run` (`run_id`)
) ENGINE = InnoDB
  DEFAULT CHARSET = utf8mb4 COMMENT ='对话 Turn 与框架消息的稳定绑定';

CREATE TABLE IF NOT EXISTS `md_chat_artifact`
(
    `artifact_id`         VARCHAR(64)  NOT NULL COMMENT '平台生成的公开文件 id',
    `turn_id`             VARCHAR(160) NOT NULL COMMENT '挂载的 Assistant Turn',
    `run_id`              VARCHAR(128) NOT NULL COMMENT '产生文件的执行',
    `root_agent_name`     VARCHAR(255) NOT NULL COMMENT '授权边界 Agent',
    `producer_agent_name` VARCHAR(255) NOT NULL COMMENT '实际生成工具所在的 Agent',
    `owner_id`            VARCHAR(255) NOT NULL COMMENT '可信主体',
    `session_id`          VARCHAR(255) NOT NULL COMMENT '会话',
    `file_name`           VARCHAR(255) NOT NULL COMMENT '清洗后的展示文件名',
    `mime_type`           VARCHAR(128) NOT NULL,
    `size_bytes`          BIGINT       NOT NULL,
    `sha256`              CHAR(64)     NOT NULL,
    `storage_bucket`      VARCHAR(128) NOT NULL,
    `storage_key`         VARCHAR(512) NOT NULL,
    `object_version_id`   VARCHAR(256)          DEFAULT NULL,
    `status`              VARCHAR(16)  NOT NULL COMMENT 'UPLOADING | READY | FAILED | EXPIRED | DELETING | DELETED',
    `operation_key`       CHAR(64)     NOT NULL COMMENT '可信工具调用幂等键',
    `failure_code`        VARCHAR(64)           DEFAULT NULL,
    `created_at_ms`       BIGINT       NOT NULL,
    `ready_at_ms`         BIGINT                DEFAULT NULL,
    `expires_at_ms`       BIGINT                DEFAULT NULL,
    `deleted_at_ms`       BIGINT                DEFAULT NULL,
    PRIMARY KEY (`artifact_id`),
    UNIQUE KEY `uk_artifact_operation` (`operation_key`),
    KEY `idx_artifact_session` (`root_agent_name`, `owner_id`, `session_id`, `created_at_ms`),
    KEY `idx_artifact_run_ready` (`run_id`, `status`, `ready_at_ms`),
    KEY `idx_artifact_turn` (`turn_id`),
    KEY `idx_artifact_expiry` (`status`, `expires_at_ms`)
) ENGINE = InnoDB
  DEFAULT CHARSET = utf8mb4 COMMENT ='对话文件元数据；正文在 TOS';

CREATE TABLE IF NOT EXISTS `md_chat_artifact_quota`
(
    `owner_id`       VARCHAR(255) NOT NULL,
    `reserved_bytes` BIGINT       NOT NULL DEFAULT 0,
    `updated_at_ms`  BIGINT       NOT NULL,
    PRIMARY KEY (`owner_id`)
) ENGINE = InnoDB
  DEFAULT CHARSET = utf8mb4 COMMENT ='Artifact 主体额度；行锁串行化并发预留';

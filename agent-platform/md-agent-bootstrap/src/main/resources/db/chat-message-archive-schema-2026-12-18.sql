-- =====================================================================================
-- 对话消息归档（2026-12-18）
-- =====================================================================================
-- md_agent_state.context 是可变模型上下文，会被压缩/裁剪，不能承担完整历史。
-- 本表只追加用户输入和最终交付回答；思考、工具过程、子 Agent 全文和压缩摘要不进入归档。
-- =====================================================================================

CREATE TABLE IF NOT EXISTS `md_chat_archive_turn`
(
    `turn_id`          VARCHAR(160) NOT NULL,
    `agent_name`       VARCHAR(255) NOT NULL,
    `owner_id`         VARCHAR(255) NOT NULL COMMENT '可信用户标识；空串表示 NULL',
    `session_id`       VARCHAR(255) NOT NULL,
    `status`           VARCHAR(16)  NOT NULL COMMENT 'RUNNING | WAITING | COMPLETED | FAILED | CANCELLED',
    `first_run_id`     VARCHAR(128) NOT NULL,
    `latest_run_id`    VARCHAR(128) NOT NULL,
    `created_at_ms`    BIGINT       NOT NULL,
    `updated_at_ms`    BIGINT       NOT NULL,
    PRIMARY KEY (`turn_id`),
    KEY `idx_archive_turn_conversation`
        (`agent_name`, `owner_id`, `session_id`, `created_at_ms`)
) ENGINE = InnoDB
  DEFAULT CHARSET = utf8mb4 COMMENT ='对话归档 Turn 状态';

CREATE TABLE IF NOT EXISTS `md_chat_archive_message`
(
    `archive_id`          BIGINT       NOT NULL AUTO_INCREMENT,
    `message_id`          VARCHAR(96)  NOT NULL COMMENT '平台归档消息 ID，幂等键',
    `turn_id`             VARCHAR(160)          DEFAULT NULL COMMENT '旧消息迁移时可能为空',
    `agent_name`          VARCHAR(255) NOT NULL,
    `owner_id`            VARCHAR(255) NOT NULL,
    `session_id`          VARCHAR(255) NOT NULL,
    `role`                VARCHAR(16)  NOT NULL COMMENT 'USER | ASSISTANT',
    `kind`                VARCHAR(24)  NOT NULL COMMENT 'USER_INPUT | FINAL_ANSWER | LEGACY_USER | LEGACY_ASSISTANT',
    `content`             MEDIUMTEXT   NOT NULL,
    `content_format`      VARCHAR(16)  NOT NULL COMMENT 'TEXT | MARKDOWN',
    `run_id`              VARCHAR(128)          DEFAULT NULL,
    `context_message_id`  VARCHAR(160)          DEFAULT NULL COMMENT 'AgentScope 消息 ID，用于对账',
    `created_at_ms`       BIGINT       NOT NULL,
    PRIMARY KEY (`archive_id`),
    UNIQUE KEY `uk_archive_message_id` (`message_id`),
    KEY `idx_archive_message_conversation`
        (`agent_name`, `owner_id`, `session_id`, `archive_id`),
    KEY `idx_archive_message_turn` (`turn_id`)
) ENGINE = InnoDB
  DEFAULT CHARSET = utf8mb4 COMMENT ='用户可见对话的追加式消息归档';

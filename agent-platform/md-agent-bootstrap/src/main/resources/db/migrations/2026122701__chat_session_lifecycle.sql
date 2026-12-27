CREATE TABLE IF NOT EXISTS `md_chat_session_lifecycle`
(
    `owner_id`        VARCHAR(255) NOT NULL COMMENT '会话所属用户；空串表示 NULL',
    `session_id`      VARCHAR(255) NOT NULL,
    `archived_at_ms`  BIGINT                DEFAULT NULL,
    `archived_by`     VARCHAR(128)          DEFAULT NULL,
    `updated_at_ms`   BIGINT       NOT NULL,
    PRIMARY KEY (`owner_id`, `session_id`),
    KEY `idx_chat_session_archived` (`archived_at_ms`)
) ENGINE = InnoDB
  DEFAULT CHARSET = utf8mb4 COMMENT ='对话会话归档状态；不复制会话事实';

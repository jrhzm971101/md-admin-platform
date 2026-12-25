-- =====================================================================================
-- 用户对话附件归档（2026-12-25）
-- =====================================================================================
-- 一条用户消息可带多张图片/多个文档。正文写 TOS，本表只保存对象 key 和展示元数据。
-- 历史接口按 message_id 批量查询后临时签发短时读取 URL，不把 Base64 大字段返回给页面。
-- =====================================================================================

CREATE TABLE IF NOT EXISTS `md_chat_archive_attachment`
(
    `archive_attachment_id` VARCHAR(64)  NOT NULL COMMENT '归档附件稳定 ID（SHA-256）',
    `message_id`            VARCHAR(96)  NOT NULL COMMENT '对应 md_chat_archive_message.message_id',
    `attachment_id`         VARCHAR(128) NOT NULL COMMENT '用户发送时的附件 ID',
    `attachment_type`       VARCHAR(16)  NOT NULL COMMENT 'IMAGE | DOCUMENT',
    `file_name`             VARCHAR(255) NOT NULL,
    `mime_type`             VARCHAR(128) NOT NULL,
    `size_bytes`            BIGINT       NOT NULL,
    `sha256`                CHAR(64)     NOT NULL,
    `storage_bucket`        VARCHAR(128) NOT NULL DEFAULT '',
    `storage_key`           VARCHAR(512) NOT NULL DEFAULT '',
    `status`                VARCHAR(16)  NOT NULL COMMENT 'READY | UNAVAILABLE',
    `created_at_ms`         BIGINT       NOT NULL,
    PRIMARY KEY (`archive_attachment_id`),
    UNIQUE KEY `uk_archive_attachment` (`message_id`, `attachment_id`),
    KEY `idx_archive_attachment_message` (`message_id`)
) ENGINE = InnoDB
  DEFAULT CHARSET = utf8mb4 COMMENT ='用户对话图片/文档附件元数据；正文在 TOS';


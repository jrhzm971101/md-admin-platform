-- =====================================================================================
-- 会话标题元数据（2026-12-18）
-- =====================================================================================
-- 会话本身来自 md_agent_run 的 (user_id, session_id) 聚合；本表只补用户可识别的名称。
-- AUTO 由首次用户输入提炼，USER 由用户右键重命名，后者永不被自动标题覆盖。
-- owner_id 空串代表原会话 user_id 为 NULL，避免复合主键里的 NULL 唯一性歧义。
-- =====================================================================================

CREATE TABLE IF NOT EXISTS `md_chat_session_meta`
(
    `owner_id`       VARCHAR(255) NOT NULL COMMENT '会话所属用户；空串表示 NULL',
    `session_id`     VARCHAR(255) NOT NULL,
    `title`          VARCHAR(120) NOT NULL,
    `title_source`   VARCHAR(16)  NOT NULL COMMENT 'AUTO | USER',
    `title_status`   VARCHAR(16)  NOT NULL COMMENT 'PENDING | READY | FAILED',
    `created_at_ms`  BIGINT       NOT NULL,
    `updated_at_ms`  BIGINT       NOT NULL,
    PRIMARY KEY (`owner_id`, `session_id`),
    KEY `idx_chat_session_title_updated` (`updated_at_ms`)
) ENGINE = InnoDB
  DEFAULT CHARSET = utf8mb4 COMMENT ='对话会话标题与重命名来源';

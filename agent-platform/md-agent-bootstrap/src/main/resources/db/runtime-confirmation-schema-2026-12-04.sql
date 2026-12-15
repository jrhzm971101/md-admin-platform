-- =====================================================================================
-- 待审批工具调用持久化（2026-12-04）
-- =====================================================================================
-- 一次 ASK 工具调用生成一条工单；工具参数只保存服务端收到的原始快照，
-- 前端审批时只能提交 approved / denied，不能篡改参数。
--
-- 状态：
--   PENDING  等待用户或审批中心处理
--   CONSUMED 已被处理（消费人、时间、模式保留）
--   EXPIRED  超过 expires_at_ms
--
-- 消费通过条件 UPDATE PENDING -> CONSUMED，保证跨副本只能成功一次。
-- =====================================================================================

CREATE TABLE IF NOT EXISTS `md_agent_confirmation`
(
    `confirmation_id` VARCHAR(64)  NOT NULL COMMENT '确认工单 id',
    `run_id`          VARCHAR(128) NOT NULL COMMENT '产生待确认调用的 run',
    `turn_id`         VARCHAR(160)          DEFAULT NULL COMMENT '稳定 Assistant Turn；旧工单为空',
    `agent_name`      VARCHAR(255) NOT NULL COMMENT 'Agent',
    `user_id`         VARCHAR(255) NOT NULL COMMENT '原申请人',
    `session_id`      VARCHAR(255) NOT NULL COMMENT '原会话',
    `reply_id`        VARCHAR(128) NOT NULL COMMENT '框架 reply id',
    `approval_mode`   VARCHAR(32)  NOT NULL DEFAULT 'SELF' COMMENT '工单固化审批人范围',
    `tool_calls_json` JSON         NOT NULL COMMENT 'ToolUseBlock 原始参数快照',
    `status`          VARCHAR(16)  NOT NULL COMMENT 'PENDING | CONSUMED | EXPIRED',
    `created_at_ms`   BIGINT       NOT NULL,
    `expires_at_ms`   BIGINT       NOT NULL,
    `consumed_at_ms`  BIGINT                DEFAULT NULL,
    `consumed_by`     VARCHAR(255)          DEFAULT NULL,
    `consume_mode`    VARCHAR(16)           DEFAULT NULL COMMENT 'USER | APPROVAL',
    `version`         BIGINT       NOT NULL DEFAULT 0,
    PRIMARY KEY (`confirmation_id`),
    KEY `idx_pending_expiry` (`status`, `expires_at_ms`),
    KEY `idx_agent_created` (`agent_name`, `created_at_ms`),
    KEY `idx_user_session` (`user_id`, `session_id`),
    KEY `idx_run` (`run_id`)
) ENGINE = InnoDB
  DEFAULT CHARSET = utf8mb4 COMMENT ='待审批工具调用工单';

-- =====================================================================================
-- 运行时执行状态机（2026-12-04）
-- =====================================================================================
-- 本表是平台运行可靠性的同步控制面，与 md_agent_run 的异步观测数据分开：
--   md_agent_run            用来回答“执行过程发生了什么”，可以异步、允许观测数据丢失；
--   md_agent_run_execution  用来回答“现在究竟谁持有这次执行”，必须同步、可抢占、可恢复。
--
-- 同一会话只能有一个活跃 run：
--   session_hash        = sha256(agentName, userId, sessionId)，永久保留；
--   active_session_key  = 活跃时等于 session_hash，进入终态时置 NULL；
--   uk_active_session   建在 active_session_key 上。
-- MySQL 唯一索引允许多个 NULL，因此同一会话可以留下多条终态历史，但最多只有一条活跃执行。
--
-- 状态机：
--   RUNNING            -> WAITING_APPROVAL | CANCEL_REQUESTED | DONE | FAILED | ORPHANED
--   WAITING_APPROVAL   -> RUNNING | CANCEL_REQUESTED | DONE | FAILED
--   CANCEL_REQUESTED   -> CANCELLED | DONE | FAILED
--   DONE / FAILED / CANCELLED / ORPHANED 为终态，不允许继续流转。
--
-- 取消必须经过 CANCEL_REQUESTED，执行方确认退出后才进入 CANCELLED；
-- owner 失联且租约过期时，由恢复流程把 RUNNING 推进到 ORPHANED。
--
-- 本脚本可重复执行。全新环境已并入 init.sql；既有环境单独执行本文件。
-- =====================================================================================

CREATE TABLE IF NOT EXISTS `md_agent_run_execution`
(
    `run_id`                 VARCHAR(128) NOT NULL COMMENT '运行 id；与 md_agent_run.run_id 对应，但不做外键',
    `agent_name`             VARCHAR(255) NOT NULL COMMENT 'agent 名',
    `user_id`                VARCHAR(255) NOT NULL COMMENT '发起人',
    `session_id`             VARCHAR(255) NOT NULL COMMENT '会话 id',
    `session_hash`           CHAR(64)     NOT NULL COMMENT 'agentName + userId + sessionId 的 SHA-256',
    `active_session_key`     CHAR(64)              DEFAULT NULL COMMENT '活跃状态等于 session_hash；终态置 NULL',
    `owner_instance`         VARCHAR(128) NOT NULL COMMENT '当前执行 owner 的实例标识',
    `status`                 VARCHAR(32)  NOT NULL COMMENT 'RUNNING | WAITING_APPROVAL | CANCEL_REQUESTED | DONE | FAILED | CANCELLED | ORPHANED',
    `definition_revision`    VARCHAR(128)          DEFAULT NULL COMMENT '本次运行使用的 Agent 定义版本或配置摘要',
    `lease_expires_at_ms`    BIGINT                DEFAULT NULL COMMENT '租约截止时间；终态为 NULL',
    `heartbeat_at_ms`        BIGINT                DEFAULT NULL COMMENT 'owner 最近一次心跳时刻',
    `cancel_requested_at_ms` BIGINT                DEFAULT NULL COMMENT '取消请求接收时刻',
    `cancel_requested_by`    VARCHAR(128)          DEFAULT NULL COMMENT '取消请求人',
    `status_reason`          VARCHAR(512)          DEFAULT NULL COMMENT '状态变化原因',
    `error_code`             VARCHAR(64)           DEFAULT NULL COMMENT '稳定的失败码',
    `error_message`          TEXT                  DEFAULT NULL COMMENT '失败摘要',
    `started_at_ms`          BIGINT       NOT NULL COMMENT '开始时刻（epoch millis）',
    `ended_at_ms`            BIGINT                DEFAULT NULL COMMENT '终态时刻；活跃状态为 NULL',
    `updated_at_ms`          BIGINT       NOT NULL COMMENT '最近状态变化时刻',
    `version`                BIGINT       NOT NULL DEFAULT 0 COMMENT '乐观锁版本',
    PRIMARY KEY (`run_id`),
    UNIQUE KEY `uk_active_session` (`active_session_key`),
    KEY `idx_status_lease` (`status`, `lease_expires_at_ms`),
    KEY `idx_session_started` (`session_hash`, `started_at_ms`),
    KEY `idx_owner_status` (`owner_instance`, `status`)
) ENGINE = InnoDB
  DEFAULT CHARSET = utf8mb4 COMMENT ='agent run 执行状态机与租约';

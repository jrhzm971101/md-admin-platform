-- =====================================================================================
-- 工具确认工单：支持子 Agent 确认目标（2026-12-25）
-- =====================================================================================
-- agent_name/session_id 仍是发起对话的父 Agent 与父会话，用于鉴权、页面归属和通知；
-- target_* 只在 Harness 转发的子 Agent 确认事件上写入，恢复时用它们进入子 Agent 自己的会话。
-- =====================================================================================

ALTER TABLE `md_agent_confirmation`
    ADD COLUMN `target_agent_name` VARCHAR(255) DEFAULT NULL
        COMMENT '子 Agent 确认时的真实目标 Agent' AFTER `session_id`,
    ADD COLUMN `target_session_id` VARCHAR(255) DEFAULT NULL
        COMMENT '子 Agent 确认时的真实目标会话' AFTER `target_agent_name`;

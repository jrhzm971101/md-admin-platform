-- =====================================================================================
-- 增量升级（2026-12-24）：md_agent_workspace 增加 per-agent isolation_scope
-- =====================================================================================
-- NULL 表示使用 agent-platform.sandbox.isolation-scope 的全局值，存量行为不变。
-- 可选值：SESSION | USER | AGENT | GLOBAL。
-- SHARED 子 Agent 不申请独立沙箱，因此其自身 isolation_scope 不参与父调用。
--
-- MySQL 8 不支持 ADD COLUMN IF NOT EXISTS；重复执行会报 Duplicate column，可跳过。
-- =====================================================================================

ALTER TABLE `md-agent-platform`.`md_agent_workspace`
    ADD COLUMN `isolation_scope` VARCHAR(16) DEFAULT NULL
        COMMENT 'Sandbox 隔离范围：SESSION|USER|AGENT|GLOBAL；空值使用全局配置'
        AFTER `workspace_path`;

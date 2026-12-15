-- 工具审批历史与后台恢复状态（2026-12-15）
--
-- 审批提交后立即结束 HTTP 请求，Agent 在后台恢复执行。本迁移保留以下事实：
--   1. 每个工具最终 allow / deny 的决定快照；
--   2. 审批人、审批时间、备注与消费模式；
--   3. Agent 恢复任务从排队、运行到完成 / 等待下一次审批 / 失败 / 取消的状态。
--
-- 已处理记录不会删除，GET /api/tool-approvals 可返回待审批与历史记录。

ALTER TABLE `md_agent_confirmation`
    ADD COLUMN `decision` VARCHAR(16) DEFAULT NULL
        COMMENT 'APPROVED | REJECTED | PARTIAL'
        AFTER `consume_mode`,
    ADD COLUMN `decision_json` JSON NULL
        COMMENT '逐项工具审批决定快照'
        AFTER `decision`,
    ADD COLUMN `decision_note` VARCHAR(1024) DEFAULT NULL
        COMMENT '审批备注'
        AFTER `decision_json`,
    ADD COLUMN `resume_status` VARCHAR(32) NOT NULL DEFAULT 'NOT_STARTED'
        COMMENT 'NOT_STARTED | SCHEDULED | RUNNING | COMPLETED | WAITING_APPROVAL | FAILED | CANCELLED'
        AFTER `decision_note`,
    ADD COLUMN `resume_error` VARCHAR(2048) DEFAULT NULL
        COMMENT '后台恢复失败原因'
        AFTER `resume_status`,
    ADD COLUMN `resume_started_at_ms` BIGINT DEFAULT NULL
        AFTER `resume_error`,
    ADD COLUMN `resume_completed_at_ms` BIGINT DEFAULT NULL
        AFTER `resume_started_at_ms`;

ALTER TABLE `md_agent_confirmation`
    ADD KEY `idx_status_created` (`status`, `created_at_ms`);

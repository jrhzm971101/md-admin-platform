-- 工具 ASK 审批人范围：SELF | ADMIN。
-- 规则上的模式决定新工单；工单上的模式在创建时固化，后续改规则不影响已等待的请求。

ALTER TABLE `md_permission_rule`
    ADD COLUMN `approval_mode` VARCHAR(32) NOT NULL DEFAULT 'SELF'
        COMMENT 'ASK 审批人：SELF | ADMIN'
        AFTER `behavior`;

ALTER TABLE `md_agent_confirmation`
    ADD COLUMN `approval_mode` VARCHAR(32) NOT NULL DEFAULT 'SELF'
        COMMENT '工单固化审批人范围'
        AFTER `reply_id`;

-- 执行链路事件结构上下文增量升级（2026-12-25）
-- 仅增加可空 JSON 列；历史事件保持 NULL，由投影层走兼容路径。

ALTER TABLE `md_agent_run_event`
    ADD COLUMN `meta` JSON DEFAULT NULL
        COMMENT '事件结构上下文：agent/session/toolCallId/key/frameworkEventType'
        AFTER `output`;

-- =====================================================================================
-- 上下文策略简化配置（2026-12-04）
-- =====================================================================================
-- 普通 REACT 禁止创建 md_agent_memory 行，因此通用策略放在 md_agent_runtime；
-- 只有 HARNESS 使用的记忆 Flush 简化字段仍放在 md_agent_memory。
-- =====================================================================================

ALTER TABLE `md_agent_runtime`
    ADD COLUMN `context_policy_mode` VARCHAR(16) NOT NULL DEFAULT 'DEFAULT'
        COMMENT 'OFF | DEFAULT | CUSTOM；REACT 控制轻量守卫，HARNESS 保留高级字段'
        AFTER `max_context_tokens`,
    ADD COLUMN `auxiliary_model_ref` VARCHAR(128) DEFAULT NULL
        COMMENT '压缩/记忆归并等辅助 LLM 的统一模型；空则回落到功能自身配置或主模型'
        AFTER `context_policy_mode`;

ALTER TABLE `md_agent_memory`
    ADD COLUMN `memory_flush_mode` VARCHAR(24) NOT NULL DEFAULT 'THROTTLED'
        COMMENT '简化记忆模式：ALWAYS | THROTTLED | COMPACTION_ONLY；显式 flush_trigger 优先'
        AFTER `flush_trigger`,
    ADD COLUMN `memory_flush_interval_ms` BIGINT DEFAULT NULL
        COMMENT 'THROTTLED 间隔；空则默认 10 分钟'
        AFTER `memory_flush_mode`;

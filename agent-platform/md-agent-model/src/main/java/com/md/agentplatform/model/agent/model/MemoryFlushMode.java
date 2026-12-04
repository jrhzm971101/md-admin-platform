package com.md.agentplatform.model.agent.model;

/** HARNESS 记忆沉淀的简化模式。 */
public enum MemoryFlushMode {
    /** 每次调用结束都 Flush。 */
    ALWAYS,

    /** 按间隔节流。 */
    THROTTLED,

    /** 只在压缩前 Flush，日常调用结束不 Flush。 */
    COMPACTION_ONLY;

    public static MemoryFlushMode parse(String raw) {
        if (raw == null || raw.isBlank()) {
            return null;
        }
        try {
            return valueOf(raw.trim().toUpperCase());
        } catch (IllegalArgumentException e) {
            return null;
        }
    }
}

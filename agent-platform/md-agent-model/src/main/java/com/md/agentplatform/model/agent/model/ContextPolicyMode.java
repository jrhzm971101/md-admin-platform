package com.md.agentplatform.model.agent.model;

/** Agent 上下文保护策略。 */
public enum ContextPolicyMode {
    /** 不做额外上下文保护。 */
    OFF,

    /** 使用平台推荐默认值。 */
    DEFAULT,

    /** 使用高级字段覆盖默认值。 */
    CUSTOM;

    public static ContextPolicyMode parseOrDefault(String raw) {
        if (raw == null || raw.isBlank()) {
            return DEFAULT;
        }
        try {
            return valueOf(raw.trim().toUpperCase());
        } catch (IllegalArgumentException e) {
            return DEFAULT;
        }
    }
}

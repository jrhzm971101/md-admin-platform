package com.md.agentplatform.model.chat.model;

import java.util.Locale;

/** ASK 规则命中的审批人范围。 */
public enum ApprovalMode {
    /** 发起调用的当前用户可以直接确认。 */
    SELF,
    /** 只有具备审批权限的管理员可以处理。 */
    ADMIN;

    public static ApprovalMode from(String raw) {
        if (raw == null || raw.isBlank()) {
            return SELF;
        }
        try {
            return valueOf(raw.trim().toUpperCase(Locale.ROOT));
        } catch (IllegalArgumentException ignored) {
            return SELF;
        }
    }

    public boolean allowsSelf() {
        return this == SELF;
    }

    public boolean allowsAdmin() {
        return this == ADMIN;
    }

    /**
     * 一批工具调用中只要出现管理员审批，整张工单就升级，避免混合审批导致
     * 同一个 ConfirmResult 同时依赖两个不同的审批主体。
     */
    public static ApprovalMode strongest(ApprovalMode left, ApprovalMode right) {
        if (left == ADMIN || right == ADMIN) {
            return ADMIN;
        }
        return SELF;
    }
}

package com.md.agentplatform.model.workspace.model;

import java.util.Locale;

/** 工作区配置的覆盖范围。 */
public enum WorkspaceConfigScope {
    AGENT,
    USER;

    public static WorkspaceConfigScope parseOrDefault(String value) {
        if (value == null || value.isBlank()) {
            return AGENT;
        }
        try {
            return valueOf(value.trim().toUpperCase(Locale.ROOT));
        } catch (IllegalArgumentException e) {
            throw new IllegalArgumentException("未知工作区配置范围: " + value);
        }
    }
}

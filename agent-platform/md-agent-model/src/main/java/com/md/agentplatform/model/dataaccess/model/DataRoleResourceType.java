package com.md.agentplatform.model.dataaccess.model;

import java.util.Locale;

/** Agent 数据角色可绑定的资源类型。 */
public enum DataRoleResourceType {
    AGENT,
    PROMPT,
    SKILL,
    MCP,
    TOOL,
    MIDDLEWARE,
    MODEL,
    WORKFLOW,
    CHANNEL,
    ENVIRONMENT,
    TOOL_GROUP,
    SCHEDULE;

    public static DataRoleResourceType parse(String raw) {
        if (raw == null || raw.isBlank()) {
            return null;
        }
        try {
            return valueOf(raw.trim().toUpperCase(Locale.ROOT));
        } catch (IllegalArgumentException e) {
            return null;
        }
    }
}

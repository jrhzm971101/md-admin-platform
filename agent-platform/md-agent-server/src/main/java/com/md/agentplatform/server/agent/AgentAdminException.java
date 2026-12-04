package com.md.agentplatform.server.agent;

import java.util.Map;

/** Agent 管理用例可预期的业务失败。HTTP 状态由 bootstrap 层统一翻译。 */
public class AgentAdminException extends RuntimeException {

    public enum Kind {
        NOT_FOUND,
        CONFLICT
    }

    private final Kind kind;
    private final Map<String, Object> details;

    private AgentAdminException(Kind kind, String message, Map<String, Object> details) {
        super(message);
        this.kind = kind;
        this.details = Map.copyOf(details);
    }

    public Kind kind() {
        return kind;
    }

    public Map<String, Object> details() {
        return details;
    }

    public static AgentAdminException notFound(String name) {
        return new AgentAdminException(Kind.NOT_FOUND, "agent 不存在: " + name, Map.of());
    }

    public static AgentAdminException conflict(String message, Map<String, Object> details) {
        return new AgentAdminException(Kind.CONFLICT, message, details);
    }
}

package com.md.agentplatform.server.runtime;

/** 取消/查询执行状态时的领域错误，由 HTTP 层映射为 404 或 403。 */
public class AgentRunControlException extends RuntimeException {

    public enum Kind {
        NOT_FOUND,
        FORBIDDEN
    }

    private final Kind kind;

    private AgentRunControlException(Kind kind, String message) {
        super(message);
        this.kind = kind;
    }

    public static AgentRunControlException notFound(String runId) {
        return new AgentRunControlException(Kind.NOT_FOUND, "run 不存在: " + runId);
    }

    public static AgentRunControlException forbidden(String runId) {
        return new AgentRunControlException(Kind.FORBIDDEN, "无权操作该 run: " + runId);
    }

    public Kind kind() {
        return kind;
    }
}

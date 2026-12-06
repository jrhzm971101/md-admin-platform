package com.md.agentplatform.server.workspace;

/** 工作区配置仓库的可翻译异常。 */
public class WorkspaceConfigException extends RuntimeException {

    public enum Kind {
        INVALID,
        NOT_FOUND,
        CONFLICT,
        UNAVAILABLE
    }

    private final Kind kind;

    public WorkspaceConfigException(Kind kind, String message) {
        super(message);
        this.kind = kind;
    }

    public WorkspaceConfigException(Kind kind, String message, Throwable cause) {
        super(message, cause);
        this.kind = kind;
    }

    public Kind kind() {
        return kind;
    }
}

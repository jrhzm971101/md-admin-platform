package com.md.agentplatform.server.artifact;

/** Artifact 领域的可预期失败；message 可直接展示，不包含存储地址或内部路径。 */
public class ArtifactException extends RuntimeException {

    public enum Kind {
        INVALID,
        QUOTA,
        NOT_FOUND,
        GONE,
        UNAVAILABLE
    }

    private final Kind kind;

    public ArtifactException(Kind kind, String message) {
        super(message);
        this.kind = kind;
    }

    public ArtifactException(Kind kind, String message, Throwable cause) {
        super(message, cause);
        this.kind = kind;
    }

    public Kind kind() {
        return kind;
    }
}

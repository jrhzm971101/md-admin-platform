package com.md.agentplatform.server.resource;

import java.util.Map;

/** 能力资源管理可预期的业务失败。 */
public class ResourceAdminException extends RuntimeException {

    public enum Kind {
        NOT_FOUND,
        CONFLICT
    }

    private final Kind kind;
    private final Map<String, Object> details;

    private ResourceAdminException(Kind kind, String message, Map<String, Object> details) {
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

    public static ResourceAdminException notFound(String kind, String name) {
        return new ResourceAdminException(Kind.NOT_FOUND, kind + " 不存在: " + name, Map.of());
    }

    public static ResourceAdminException conflict(String message) {
        return new ResourceAdminException(Kind.CONFLICT, message, Map.of());
    }

    public static ResourceAdminException referenced(String message, String field, Object resources) {
        return new ResourceAdminException(Kind.CONFLICT, message, Map.of(field, resources));
    }
}

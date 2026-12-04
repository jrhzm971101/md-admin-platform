package com.md.agentplatform.server.dataaccess;

import com.md.agentplatform.model.dataaccess.model.DataRoleResourceType;

/** 平台权限或数据资源范围不满足。 */
public class ResourceAuthorizationException extends RuntimeException {

    private final String code;
    private final Object detail;

    public ResourceAuthorizationException(String message, String code, Object detail) {
        super(message);
        this.code = code;
        this.detail = detail;
    }

    public String code() {
        return code;
    }

    public Object detail() {
        return detail;
    }

    public static ResourceAuthorizationException permission(String permission) {
        return new ResourceAuthorizationException(
                "缺少平台操作权限: " + permission,
                "PLATFORM_PERMISSION_DENIED",
                java.util.Map.of("permission", permission));
    }

    public static ResourceAuthorizationException resource(
            DataRoleResourceType type,
            String key) {
        return new ResourceAuthorizationException(
                "没有资源访问权限: " + type + "/" + key,
                "RESOURCE_ACCESS_DENIED",
                java.util.Map.of("resourceType", type.name(), "resourceKey", key));
    }
}

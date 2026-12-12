package com.md.agentplatform.security;

import com.md.agentplatform.server.dataaccess.DataRoleAccessService;
import com.md.agentplatform.model.dataaccess.model.DataRoleResourceType;
import org.springframework.security.core.Authentication;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.stereotype.Component;

/**
 * {@code @PreAuthorize} 可调用的资源授权 Bean。
 *
 * <p>表达式只负责调用这里；资源键解析、owner 判断和数据角色查询全部留在服务层。
 */
@Component("resourceAccessAuthorizer")
public class ResourceAccessAuthorizer {

    private final DataRoleAccessService authorization;

    public ResourceAccessAuthorizer(DataRoleAccessService authorization) {
        this.authorization = authorization;
    }

    public boolean requireResource(
            Authentication authentication,
            String resourceType,
            String resourceKey) {
        DataRoleResourceType type = DataRoleResourceType.parse(resourceType);
        if (type == null) {
            throw new IllegalArgumentException("未知资源类型: " + resourceType);
        }
        authorization.requireResourceAccess(jwt(authentication), type, resourceKey);
        return true;
    }

    public boolean requireAgentInvocation(
            Authentication authentication,
            String agentId) {
        authorization.requireAgentInvocation(jwt(authentication), agentId);
        return true;
    }

    /**
     * 平台操作权限的统一 SpEL 入口。
     *
     * <p>全局 ADMIN、SUPER_ADMIN 和 Agent 平台 admin 不要求 JWT 中重复携带
     * {@code agent:use}/{@code agent:manage}，由服务层统一放行。
     */
    public boolean hasPlatformPermission(
            Authentication authentication,
            String permission) {
        return authorization.hasPermission(jwt(authentication), permission);
    }

    private static Jwt jwt(Authentication authentication) {
        if (authentication != null && authentication.getPrincipal() instanceof Jwt jwt) {
            return jwt;
        }
        // 安全关闭时由 DataRoleAccessService 按本地调试模式放行；开启时无 JWT 会拒绝。
        return null;
    }
}

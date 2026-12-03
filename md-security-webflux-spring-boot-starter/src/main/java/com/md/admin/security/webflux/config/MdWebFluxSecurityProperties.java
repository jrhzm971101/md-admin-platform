package com.md.admin.security.webflux.config;

import org.springframework.boot.context.properties.ConfigurationProperties;

import java.util.List;

/**
 * WebFlux 业务平台资源服务器配置。
 *
 * <pre>
 * md:
 *   security:
 *     enabled: true
 *     jwks-uri: http://md-iam:9090/auth/jwks
 *     issuer: http://md-iam:9090
 *     platform-code: agent
 *     permit-all:
 *       - /actuator/health
 * </pre>
 */
@ConfigurationProperties(prefix = "md.security")
public record MdWebFluxSecurityProperties(
        Boolean enabled,
        String jwksUri,
        String issuer,
        String roleClaim,
        String rolePrefix,
        String platformCode,
        String platformRoleClaim,
        String platformRoleCodesClaim,
        String platformPermissionClaim,
        List<String> permitAll) {

    public MdWebFluxSecurityProperties {
        if (enabled == null) {
            enabled = true;
        }
        if (jwksUri == null || jwksUri.isBlank()) {
            jwksUri = "http://localhost:9090/auth/jwks";
        }
        if (issuer == null) {
            issuer = "";
        }
        if (roleClaim == null || roleClaim.isBlank()) {
            roleClaim = "role";
        }
        if (rolePrefix == null) {
            rolePrefix = "ROLE_";
        }
        if (platformCode == null) {
            platformCode = "";
        }
        if (platformRoleClaim == null || platformRoleClaim.isBlank()) {
            platformRoleClaim = "platform_roles";
        }
        if (platformRoleCodesClaim == null || platformRoleCodesClaim.isBlank()) {
            platformRoleCodesClaim = "platform_role_codes";
        }
        if (platformPermissionClaim == null || platformPermissionClaim.isBlank()) {
            platformPermissionClaim = "platform_permissions";
        }
        if (permitAll == null) {
            permitAll = List.of();
        }
    }

    public boolean authEnabled() {
        return enabled == null || enabled;
    }
}

package com.md.admin.security.webflux;

import com.md.admin.security.webflux.authority.PlatformAuthorityConverter;
import com.md.admin.security.webflux.config.MdWebFluxSecurityProperties;
import org.junit.jupiter.api.Test;
import org.springframework.security.core.GrantedAuthority;
import org.springframework.security.oauth2.jwt.Jwt;

import java.util.Collection;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;

class PlatformAuthorityConverterTest {

    private static final MdWebFluxSecurityProperties PROPERTIES =
            new MdWebFluxSecurityProperties(
                    true,
                    "http://localhost/jwks",
                    "http://issuer",
                    "role",
                    "ROLE_",
                    "agent",
                    "platform_roles",
                    "platform_role_codes",
                    "platform_permissions",
                    List.of());

    @Test
    void mapsGlobalRolePlatformRolesAndPermissions() {
        Jwt jwt = Jwt.withTokenValue("token")
                .header("alg", "none")
                .claim("role", "VIEWER")
                .claim("platform_roles", Map.of("agent", "AGENT_USER"))
                .claim("platform_role_codes", Map.of(
                        "agent", List.of("AGENT_MAINTAINER", "AGENT_APPROVER"),
                        "data", List.of("DATA_ADMIN")))
                .claim("platform_permissions", Map.of(
                        "agent", List.of("agent:use", "approval:review"),
                        "data", List.of("data:admin")))
                .build();

        Collection<GrantedAuthority> authorities =
                PlatformAuthorityConverter.convert(jwt, PROPERTIES);

        assertEquals(
                List.of(
                        "ROLE_VIEWER",
                        "ROLE_AGENT_USER",
                        "ROLE_AGENT_MAINTAINER",
                        "ROLE_AGENT_APPROVER",
                        "agent:use",
                        "approval:review"),
                authorities.stream().map(GrantedAuthority::getAuthority).toList());
    }

    @Test
    void ignoresOtherPlatformsAndBlankPlatformCode() {
        Jwt jwt = Jwt.withTokenValue("token")
                .header("alg", "none")
                .claim("platform_permissions", Map.of("data", List.of("data:admin")))
                .build();

        assertFalse(
                PlatformAuthorityConverter.convert(jwt, PROPERTIES).stream()
                        .map(GrantedAuthority::getAuthority)
                        .toList()
                        .contains("data:admin"));

        MdWebFluxSecurityProperties noPlatform = new MdWebFluxSecurityProperties(
                true, "http://localhost/jwks", "http://issuer",
                "role", "ROLE_", "", "platform_roles",
                "platform_role_codes", "platform_permissions", List.of());
        assertFalse(
                PlatformAuthorityConverter.convert(jwt, noPlatform).stream()
                        .map(GrantedAuthority::getAuthority)
                        .toList()
                        .contains("data:admin"));
    }
}

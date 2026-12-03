package com.md.admin.iam.service;

import com.md.admin.common.core.exception.BizException;
import org.junit.jupiter.api.Test;
import org.springframework.security.oauth2.jwt.Jwt;

import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class RbacAccessGuardTest {

    private final RbacAccessGuard guard = new RbacAccessGuard();

    @Test
    void globalAdminDoesNotImplicitlyManagePersonnel() {
        Jwt jwt = jwt("ADMIN", Map.of());

        assertThatThrownBy(() -> guard.requireUserManage(jwt))
                .isInstanceOf(BizException.class)
                .extracting("code")
                .isEqualTo(403);
    }

    @Test
    void personnelPermissionAllowsUserManagement() {
        Jwt jwt = jwt("VIEWER", Map.of(
                "personnel", List.of("user:read", "user:manage")));

        assertThatCode(() -> guard.requireUserRead(jwt)).doesNotThrowAnyException();
        assertThatCode(() -> guard.requireUserManage(jwt)).doesNotThrowAnyException();
        assertThatCode(() -> guard.requireUserAccessRead(jwt, "agent"))
                .doesNotThrowAnyException();
    }

    @Test
    void roleAdministrationIsTenantScoped() {
        Jwt jwt = jwt("VIEWER", Map.of(
                "agent", List.of("access:role:manage"),
                "data", List.of("access:member:read")));

        assertThatCode(() -> guard.requireRoleManage(jwt, "agent")).doesNotThrowAnyException();
        assertThatCode(() -> guard.requireRoleRead(jwt, "data")).doesNotThrowAnyException();
        assertThatThrownBy(() -> guard.requireRoleManage(jwt, "data"))
                .isInstanceOf(BizException.class);
        assertThatThrownBy(() -> guard.requireRoleRead(jwt, "personnel"))
                .isInstanceOf(BizException.class);
    }

    @Test
    void superAdminBypassesPlatformPermissions() {
        Jwt jwt = jwt("SUPER_ADMIN", Map.of());

        assertThatCode(() -> guard.requireUserManage(jwt)).doesNotThrowAnyException();
        assertThatCode(() -> guard.requireRoleManage(jwt, "agent")).doesNotThrowAnyException();
        assertThatCode(() -> guard.requireRoleManage(jwt, "data")).doesNotThrowAnyException();
    }

    private static Jwt jwt(String globalRole, Map<String, List<String>> permissions) {
        return Jwt.withTokenValue("test-token")
                .header("alg", "none")
                .subject("7")
                .claim("role", globalRole)
                .claim("platform_permissions", permissions)
                .build();
    }
}

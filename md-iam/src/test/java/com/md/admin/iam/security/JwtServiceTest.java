package com.md.admin.iam.security;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.oauth2.jwt.JwtDecoder;
import org.springframework.security.oauth2.jwt.NimbusJwtDecoder;

import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.Objects;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class JwtServiceTest {

    @TempDir
    Path tempDir;

    private JwtKeyStore keyStore() throws Exception {
        JwtProperties props = new JwtProperties();
        // 指到临时目录：单测不该往模块目录里写密钥文件。
        props.setKeyStoreFile(tempDir.resolve("jwt.pem").toString());
        JwtKeyStore store = new JwtKeyStore(props);
        store.init();
        return store;
    }

    private TokenSubject subject(int permissionVersion) {
        return new TokenSubject("1", "zhangsan", "张三", "USER",
                List.of("agent", "data"), Map.of("agent", "VIEWER", "data", "ADMIN"),
                Map.of("agent", List.of("AGENT_USER"), "data", List.of("DATA_ADMIN")),
                Map.of("agent", List.of("agent:use"), "data", List.of("data:read", "data:manage")),
                permissionVersion, "local");
    }

    @Test
    void issue_writesIdentityClaims() throws Exception {
        JwtKeyStore keyStore = keyStore();
        String token = new JwtService(keyStore).issue(subject(7));

        Jwt jwt = NimbusJwtDecoder.withPublicKey(keyStore.publicKey()).build().decode(token);

        assertEquals("1", jwt.getSubject());
        assertEquals("zhangsan", jwt.getClaimAsString("preferred_username"));
        assertEquals("张三", jwt.getClaimAsString("display_name"));
        assertEquals("USER", jwt.getClaimAsString("role"));
        assertEquals(List.of("agent", "data"), jwt.getClaimAsStringList("platforms"));
        assertEquals("local", jwt.getClaimAsString("auth_provider"));
        assertEquals("http://localhost:9090", jwt.getClaimAsString("iss"));
    }

    /**
     * platform_roles 必须真的写进票里：平台侧靠它判"本平台内是什么角色"，
     * 少这个 claim，数据平台就只能拿全局角色判权限，user_platform.role 等于白存。
     */
    @Test
    void issue_writesPlatformRoles() throws Exception {
        JwtKeyStore keyStore = keyStore();
        String token = new JwtService(keyStore).issue(subject(1));

        Jwt jwt = NimbusJwtDecoder.withPublicKey(keyStore.publicKey()).build().decode(token);

        assertEquals(Map.of("agent", "VIEWER", "data", "ADMIN"), jwt.getClaim("platform_roles"));
        assertEquals(Map.of("agent", List.of("AGENT_USER"), "data", List.of("DATA_ADMIN")),
                jwt.getClaim("platform_role_codes"));
        assertEquals(Map.of("agent", List.of("agent:use"), "data", List.of("data:read", "data:manage")),
                jwt.getClaim("platform_permissions"));
    }

    /** pv 是"权限变更后旧票立刻失效"的抓手，必须真的写进票里。 */
    @Test
    void issue_writesPermissionVersion() throws Exception {
        JwtKeyStore keyStore = keyStore();
        String token = new JwtService(keyStore).issue(subject(7));

        Jwt jwt = NimbusJwtDecoder.withPublicKey(keyStore.publicKey()).build().decode(token);

        Object pv = jwt.getClaim("pv");
        assertTrue(pv instanceof Number, "pv 应该是数字");
        assertEquals(7, ((Number) pv).intValue());
    }

    /** 登出要能点名作废"这一张"票，票号撞了就会误伤别人的登录。 */
    @Test
    void issue_givesEveryTokenItsOwnJti() throws Exception {
        JwtKeyStore keyStore = keyStore();
        JwtService jwtService = new JwtService(keyStore);
        JwtDecoder decoder = NimbusJwtDecoder.withPublicKey(keyStore.publicKey()).build();

        String first = decoder.decode(jwtService.issue(subject(1))).getId();
        String second = decoder.decode(jwtService.issue(subject(1))).getId();

        assertTrue(Objects.requireNonNull(first).length() >= 32, "jti 应该是 UUID 级别的随机串");
        assertNotEquals(first, second);
    }
}

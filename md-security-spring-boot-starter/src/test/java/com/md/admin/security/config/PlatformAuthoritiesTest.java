package com.md.admin.security.config;

import org.junit.jupiter.api.Test;
import org.springframework.security.core.GrantedAuthority;
import org.springframework.security.oauth2.jwt.Jwt;

import java.util.Collection;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 平台角色 -> authority 的映射。
 *
 * <p>为什么值得单独测：这块决定"数据平台里谁能改配置"。映射错了不会报错，
 * 只会表现成"某个入口莫名 403"或者反过来"该拦住的人进去了"，都是上线后才发现的类型。
 */
class PlatformAuthoritiesTest {

    private static final String CLAIM = "platform_roles";

    private Jwt jwtWith(Map<String, Object> platformRoles) {
        return Jwt.withTokenValue("t")
                .header("alg", "RS256")
                .claim("platform_roles", platformRoles)
                .build();
    }

    @Test
    void 只映射本平台那一项() {
        Jwt jwt = jwtWith(Map.of("data", "ADMIN", "agent", "VIEWER"));

        Collection<GrantedAuthority> authorities =
                MdSecurityAutoConfiguration.platformAuthorities(jwt, "data", CLAIM, "ROLE_");

        assertEquals(List.of("ROLE_ADMIN"), authorities.stream().map(GrantedAuthority::getAuthority).toList());
    }

    @Test
    void 没配平台编码时不映射任何权限() {
        Jwt jwt = jwtWith(Map.of("data", "ADMIN"));

        assertTrue(MdSecurityAutoConfiguration.platformAuthorities(jwt, "", CLAIM, "ROLE_").isEmpty());
        assertTrue(MdSecurityAutoConfiguration.platformAuthorities(jwt, null, CLAIM, "ROLE_").isEmpty());
    }

    @Test
    void 不是本平台成员时没有权限() {
        Jwt jwt = jwtWith(Map.of("agent", "ADMIN"));

        assertTrue(MdSecurityAutoConfiguration.platformAuthorities(jwt, "data", CLAIM, "ROLE_").isEmpty());
    }

    @Test
    void claim缺失或格式不对时不会抛异常() {
        Jwt withoutClaim = Jwt.withTokenValue("t").header("alg", "RS256").claim("role", "ADMIN").build();
        assertTrue(MdSecurityAutoConfiguration.platformAuthorities(withoutClaim, "data", CLAIM, "ROLE_").isEmpty());

        // platform_roles 被写成字符串（比如换了签发方）时也不该把请求炸成 500
        Jwt wrongShape = Jwt.withTokenValue("t").header("alg", "RS256").claim(CLAIM, "data=ADMIN").build();
        assertTrue(MdSecurityAutoConfiguration.platformAuthorities(wrongShape, "data", CLAIM, "ROLE_").isEmpty());
    }
}

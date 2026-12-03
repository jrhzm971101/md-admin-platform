package com.md.admin.iam.security;

import com.nimbusds.jose.JWSAlgorithm;
import com.nimbusds.jose.JWSHeader;
import com.nimbusds.jose.crypto.RSASSASigner;
import com.nimbusds.jwt.JWTClaimsSet;
import com.nimbusds.jwt.SignedJWT;
import org.springframework.stereotype.Service;

import java.util.Date;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * 签发平台 JWT（RS256）。
 * claims: sub=userId, preferred_username, display_name, role(全局), platforms(可进入的平台),
 * platform_roles(平台内角色), pv(权限版本), jti(票号), auth_provider。
 *
 * <p>两个容易忽略的 claim：
 * <ul>
 *   <li>{@code jti}：登出时要能点名单张票作废，没有票号就只能等它自然过期；</li>
 *   <li>{@code pv}：对应 platform_user.permission_version。角色/成员一变就 +1，
 *       下游拿旧 pv 的票一律拒绝 —— 否则"把人踢出数据平台"最多要等一个 TTL 才生效。</li>
 * </ul>
 *
 * <p>{@code platforms} 与 {@code platform_roles} 是两个 claim，不是重复：
 * platforms 是"能进哪些平台"（网关按它做粗准入），platform_roles 是"进去以后是什么角色"
 * （平台自己按它做细授权）。网关不看后者，平台不看前者。
 */
@Service
public class JwtService {

    private final JwtKeyStore keyStore;

    public JwtService(JwtKeyStore keyStore) {
        this.keyStore = keyStore;
    }

    public String issue(TokenSubject subject) {
        try {
            long now = System.currentTimeMillis();
            JWTClaimsSet.Builder builder = new JWTClaimsSet.Builder()
                    .issuer(keyStore.issuer())
                    .subject(subject.userId())
                    .claim("preferred_username", subject.username())
                    .claim("role", subject.role())
                    .claim("platforms", subject.platforms() == null ? List.of() : subject.platforms())
                    .claim("platform_roles", subject.platformRoles() == null ? Map.of() : subject.platformRoles())
                    .claim("platform_role_codes",
                            subject.platformRoleCodes() == null ? Map.of() : subject.platformRoleCodes())
                    .claim("platform_permissions",
                            subject.platformPermissions() == null ? Map.of() : subject.platformPermissions())
                    .claim("pv", subject.permissionVersion())
                    .claim("auth_provider", subject.authProvider())
                    .issueTime(new Date(now))
                    .expirationTime(new Date(now + keyStore.ttlSeconds() * 1000L))
                    .jwtID(UUID.randomUUID().toString());
            if (subject.displayName() != null && !subject.displayName().isBlank()) {
                builder.claim("display_name", subject.displayName());
            }
            JWSHeader header = new JWSHeader.Builder(JWSAlgorithm.RS256)
                    .keyID(keyStore.signingKey().getKeyID())
                    .build();
            SignedJWT signed = new SignedJWT(header, builder.build());
            signed.sign(new RSASSASigner(keyStore.signingKey()));
            return signed.serialize();
        } catch (Exception e) {
            throw new IllegalStateException("签发 JWT 失败", e);
        }
    }
}

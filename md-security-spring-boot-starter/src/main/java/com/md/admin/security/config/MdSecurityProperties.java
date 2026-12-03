package com.md.admin.security.config;

import org.springframework.boot.context.properties.ConfigurationProperties;

import java.util.List;

/**
 * 业务平台侧资源服务器配置。
 *
 * <pre>
 * md:
 *   security:
 *     enabled: true                # false 时全部放行（本地/测试）
 *     jwks-uri: http://md-iam:9090/auth/jwks
 *     issuer: http://md-iam:9090   # 配置后校验 JWT 的 iss
 *     role-claim: role
 *     role-prefix: ROLE_
 *     platform-code: data          # 本服务的平台编码；配上才读票里的平台角色
 *     platform-role-claim: platform_roles
 *     permit-all: /actuator/health, /error
 * </pre>
 *
 * <p><b>刻意用 record（构造器绑定），不要改回带 getter/setter 的普通类。</b>
 * 实测（Boot 3.5.2 + YAML 属性源）：JavaBeanBinder 会让"按字母序排在 List 属性之后的
 * 标量属性"绑不上，而且不报错、不打日志。这个类的字母序是
 * enabled / issuer / jwksUri / permitAll(List) / platformCode / platformRoleClaim /
 * roleClaim / rolePrefix —— 后四个全排在 List 后面，全都会被静默丢掉
 * （role-claim / role-prefix 以前只是碰巧和默认值一样，所以没暴露）。
 * 换成 record 走构造器绑定就没有这个问题。
 */
@ConfigurationProperties(prefix = "md.security")
public record MdSecurityProperties(
        Boolean enabled,
        String jwksUri,
        String issuer,
        String roleClaim,
        String rolePrefix,
        String platformCode,
        String platformRoleClaim,
        List<String> permitAll) {

    /** 默认值只能写在紧凑构造器里：record 的字段不允许带初始化器。 */
    public MdSecurityProperties {
        if (enabled == null) {
            enabled = true;
        }
        if (jwksUri == null) {
            jwksUri = "http://localhost:9090/auth/jwks";
        }
        if (issuer == null) {
            issuer = "";
        }
        if (roleClaim == null) {
            roleClaim = "role";
        }
        if (rolePrefix == null) {
            rolePrefix = "ROLE_";
        }
        if (platformCode == null) {
            platformCode = "";
        }
        if (platformRoleClaim == null) {
            platformRoleClaim = "platform_roles";
        }
        if (permitAll == null) {
            permitAll = List.of();
        }
    }

    /**
     * 是否启用鉴权。
     * true  = 验 JWT 后再授权（默认，生产必须是这个）。
     * false = 注册一条全放行的过滤链，并且不再创建 JwtDecoder（本地调试/测试用），启动时会打 WARN。
     */
    public boolean authEnabled() {
        return enabled == null || enabled;
    }
}

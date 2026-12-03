package com.md.admin.security.config;

import com.md.admin.security.web.CurrentUserArgumentResolver;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.autoconfigure.AutoConfiguration;
import org.springframework.boot.autoconfigure.condition.ConditionalOnClass;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.security.core.GrantedAuthority;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.config.annotation.web.configuration.EnableWebSecurity;
import org.springframework.security.config.annotation.web.configurers.AbstractHttpConfigurer;
import org.springframework.security.config.http.SessionCreationPolicy;
import org.springframework.security.config.Customizer;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.oauth2.jwt.JwtDecoder;
import org.springframework.security.oauth2.jwt.JwtValidators;
import org.springframework.security.oauth2.jwt.NimbusJwtDecoder;
import org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationConverter;
import org.springframework.security.oauth2.server.resource.authentication.JwtGrantedAuthoritiesConverter;
import org.springframework.security.web.SecurityFilterChain;
import org.springframework.web.method.support.HandlerMethodArgumentResolver;
import org.springframework.web.servlet.config.annotation.WebMvcConfigurer;

import java.util.Collection;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;

/**
 * 业务平台 resource-server 自动配置：
 * 验 md-iam 签发的 JWT（拉 jwks-uri），把 JWT 角色字段映射为 {@code ROLE_*} authority，
 * 提供 {@code @CurrentUser} 参数注入。
 *
 * <p><b>{@code md.security.enabled=false} 的语义 = 注册一条全放行的过滤链</b>（本地/测试用）。
 * 这一点刻意不交给类上的 {@code @ConditionalOnProperty}：那样整条链不会被注册，请求随即落到
 * Spring Boot 的默认安全链上，结果是"把鉴权关掉反而全部 401"（实测过）。
 */
@AutoConfiguration
@ConditionalOnClass({SecurityFilterChain.class, JwtDecoder.class})
@EnableConfigurationProperties(MdSecurityProperties.class)
@EnableWebSecurity
public class MdSecurityAutoConfiguration {

    private static final Logger log = LoggerFactory.getLogger(MdSecurityAutoConfiguration.class);

    @Bean
    @ConditionalOnMissingBean
    @ConditionalOnProperty(prefix = "md.security", name = "enabled", havingValue = "true", matchIfMissing = true)
    public JwtDecoder jwtDecoder(MdSecurityProperties props) {
        NimbusJwtDecoder decoder = NimbusJwtDecoder.withJwkSetUri(props.jwksUri()).build();
        if (props.issuer() != null && !props.issuer().isBlank()) {
            decoder.setJwtValidator(JwtValidators.createDefaultWithIssuer(props.issuer()));
        }
        return decoder;
    }

    @Bean
    @ConditionalOnMissingBean
    public SecurityFilterChain securityFilterChain(HttpSecurity http, MdSecurityProperties props) throws Exception {
        if (!props.authEnabled()) {
            return permitAllFilterChain(http);
        }
        // 启动时把生效的鉴权参数打出来：这些值散在 yml / 环境变量 / Nacos 三处，
        // 绑错了只会表现成"接口莫名 401"或"限流把人拦了"，没有这行日志很难判断端上到底是哪套值。
        log.info("[md-security] 鉴权已启用 jwks={} issuer='{}' 角色字段={} 本平台={} 放行 {} 条",
                props.jwksUri(), props.issuer(), props.roleClaim(),
                props.platformCode().isBlank() ? "<未配置>" : props.platformCode(), props.permitAll().size());
        String[] permit = props.permitAll().toArray(new String[0]);
        JwtAuthenticationConverter converter = jwtAuthenticationConverter(props);
        http.csrf(AbstractHttpConfigurer::disable)
                // 服务自己定义 CorsConfigurationSource Bean 才生效；没定义就是空转。
                // 挂在 Spring Security 上而不是只加 WebMvcConfigurer：预检和鉴权要一起过，
                // 否则 OPTIONS 预检先被鉴权拦掉，浏览器连正式请求都发不出去。
                .cors(Customizer.withDefaults())
                .sessionManagement(s -> s.sessionCreationPolicy(SessionCreationPolicy.STATELESS))
                .authorizeHttpRequests(auth -> auth
                        .requestMatchers(permit).permitAll()
                        .anyRequest().authenticated())
                .oauth2ResourceServer(o -> o.jwt(j -> j.jwtAuthenticationConverter(converter)));
        return http.build();
    }

    /**
     * 关闭鉴权时使用的过滤链：所有请求放行，且**刻意不配置 oauth2ResourceServer**。
     *
     * <p>省掉 bearer filter 是必须的：只要它挂着，带一个过期/伪造的 Authorization 头，
     * 即使目标路径在白名单里也会被 entry point 拦成 401（实测）。
     * 那会变成"鉴权都关了，还得带一个正确的 token"，比不关更难查。
     */
    private SecurityFilterChain permitAllFilterChain(HttpSecurity http) throws Exception {
        log.warn("[md-security] md.security.enabled=false：鉴权已关闭，所有请求一律放行。"
                + "仅限本地调试/测试，生产环境必须置回 true。");
        http.csrf(AbstractHttpConfigurer::disable)
                .cors(Customizer.withDefaults())
                .authorizeHttpRequests(auth -> auth.anyRequest().permitAll());
        return http.build();
    }

    private JwtAuthenticationConverter jwtAuthenticationConverter(MdSecurityProperties props) {
        JwtGrantedAuthoritiesConverter gac = new JwtGrantedAuthoritiesConverter();
        gac.setAuthoritiesClaimName(props.roleClaim());
        gac.setAuthorityPrefix(props.rolePrefix());
        JwtAuthenticationConverter converter = new JwtAuthenticationConverter();
        converter.setJwtGrantedAuthoritiesConverter(jwt -> {
            Collection<GrantedAuthority> authorities = new LinkedHashSet<>(gac.convert(jwt));
            authorities.addAll(platformAuthorities(jwt, props.platformCode(),
                    props.platformRoleClaim(), props.rolePrefix()));
            return authorities;
        });
        return converter;
    }

    @Bean
    @ConditionalOnMissingBean
    public CurrentUserArgumentResolver currentUserArgumentResolver() {
        return new CurrentUserArgumentResolver();
    }

    @Bean
    @ConditionalOnMissingBean
    public WebMvcConfigurer mdSecurityWebMvcConfigurer(CurrentUserArgumentResolver resolver) {
        return new WebMvcConfigurer() {
            @Override
            public void addArgumentResolvers(List<HandlerMethodArgumentResolver> resolvers) {
                resolvers.add(resolver);
            }
        };
    }

    /**
     * 本平台角色 -> authority。
     *
     * <p>票里 {@code platform_roles} 是 {平台编码: 角色}。全局 role 回答的是"这个人在整个
     * 平台体系里是什么角色"，而"谁是数据平台的管理员"记在 user_platform.role 上，
     * 两者可以不一样。只取本服务所属平台那一项，映射成 {@code ROLE_<角色>}，
     * 平台内就可以直接写 {@code @PreAuthorize("hasRole('ADMIN')")}。
     *
     * <p>服务没配 platform-code 时返回空：不猜、不默认取某一个，配错了宁可没有权限。
     */
    public static Collection<GrantedAuthority> platformAuthorities(Jwt jwt, String platformCode,
                                                                   String claimName, String prefix) {
        if (platformCode == null || platformCode.isBlank()) {
            return List.of();
        }
        Object claim = jwt.getClaims().get(claimName);
        if (!(claim instanceof Map<?, ?> roles)) {
            return List.of();
        }
        Object role = roles.get(platformCode);
        if (role == null || String.valueOf(role).isBlank()) {
            return List.of();
        }
        return List.of(new SimpleGrantedAuthority(prefix + role));
    }
}

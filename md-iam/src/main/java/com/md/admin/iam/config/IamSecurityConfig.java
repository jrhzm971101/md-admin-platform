package com.md.admin.iam.config;

import com.md.admin.iam.security.JwtKeyStore;
import com.md.admin.iam.service.TokenRevocationService;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.dao.DataAccessException;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.security.oauth2.core.DelegatingOAuth2TokenValidator;
import org.springframework.security.oauth2.core.OAuth2Error;
import org.springframework.security.oauth2.core.OAuth2TokenValidator;
import org.springframework.security.oauth2.core.OAuth2TokenValidatorResult;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.oauth2.jwt.JwtValidators;
import org.springframework.security.oauth2.jwt.NimbusReactiveJwtDecoder;
import org.springframework.security.oauth2.jwt.ReactiveJwtDecoder;
import org.springframework.web.cors.reactive.CorsConfigurationSource;
import org.springframework.web.cors.reactive.UrlBasedCorsConfigurationSource;
import org.springframework.web.cors.CorsConfiguration;

import java.time.Duration;

@Configuration
public class IamSecurityConfig {

    private static final Logger log = LoggerFactory.getLogger(IamSecurityConfig.class);

    @Bean
    public PasswordEncoder passwordEncoder() {
        return new BCryptPasswordEncoder();
    }

    /**
     * md-iam 自身作为资源服务器验签：直接用本地公钥，不通过 HTTP 回拉 /auth/jwks；
     * 同时校验 exp 与 iss，再加一条"票号是否已被登出作废"。
     */
    @Bean
    public ReactiveJwtDecoder reactiveJwtDecoder(
            JwtKeyStore keyStore, TokenRevocationService revocationService) {
        NimbusReactiveJwtDecoder decoder =
                NimbusReactiveJwtDecoder.withPublicKey(keyStore.publicKey()).build();
        decoder.setJwtValidator(new DelegatingOAuth2TokenValidator<>(
                JwtValidators.createDefaultWithIssuer(keyStore.issuer()),
                revokedTokenValidator(revocationService)));
        return decoder;
    }

    /**
     * 黑名单校验。
     *
     * <p>查库失败时 <b>按已失效处理</b>（fail-closed）：iam 本来就要连库才能登录，
     * 库挂了却继续放行已经登出的票，等于把"登出"做成摆设。
     */
    private static OAuth2TokenValidator<Jwt> revokedTokenValidator(TokenRevocationService revocationService) {
        return jwt -> {
            try {
                if (revocationService.isRevoked(jwt.getId())) {
                    return OAuth2TokenValidatorResult.failure(
                            new OAuth2Error("invalid_token", "令牌已失效，请重新登录", null));
                }
                return OAuth2TokenValidatorResult.success();
            } catch (DataAccessException e) {
                log.error("校验令牌黑名单失败，按已失效处理", e);
                return OAuth2TokenValidatorResult.failure(
                        new OAuth2Error("invalid_token", "无法校验令牌状态", null));
            }
        };
    }

    /**
     * CORS。
     *
     * <p>默认**空**：门户和各平台与 iam 同域（本地走 vite 代理），跨域不是正常路径；
     * 配了 {@code md.iam.cors.allowed-origins} 才生效（列表为空时这里不注册任何来源，
     * 效果等同不开）。刻意不支持 {@code *} —— 带 Bearer 的接口放开通配来源，
     * 等于把这个接口租给任何网页。
     */
    @Bean
    public CorsConfigurationSource corsConfigurationSource(IamProperties properties) {
        UrlBasedCorsConfigurationSource source = new UrlBasedCorsConfigurationSource();
        var origins = properties.getCors().getAllowedOrigins();
        if (origins == null || origins.isEmpty()) {
            return source;
        }
        CorsConfiguration config = new CorsConfiguration();
        config.setAllowedOrigins(origins);
        config.setAllowedMethods(java.util.List.of("GET", "POST", "PUT", "DELETE", "OPTIONS"));
        config.setAllowedHeaders(java.util.List.of(
                "Authorization", "Content-Type", "X-Internal-Token", "X-Request-ID", "X-Trace-ID"));
        config.setExposedHeaders(java.util.List.of("X-Request-ID", "X-Trace-ID"));
        // 不用 cookie，凭据走 Authorization 头，所以不开 allowCredentials。
        config.setAllowCredentials(false);
        config.setMaxAge(Duration.ofHours(1));
        source.registerCorsConfiguration("/**", config);
        log.info("[md-iam] CORS 已开启，允许来源: {}", origins);
        return source;
    }
}

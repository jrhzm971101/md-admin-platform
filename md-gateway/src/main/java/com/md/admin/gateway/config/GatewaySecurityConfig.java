package com.md.admin.gateway.config;

import com.md.admin.gateway.security.TokenRevocationCache;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.io.buffer.DataBuffer;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.security.authorization.AuthorizationDecision;
import org.springframework.security.authorization.ReactiveAuthorizationManager;
import org.springframework.security.config.annotation.web.reactive.EnableWebFluxSecurity;
import org.springframework.security.config.web.server.ServerHttpSecurity;
import org.springframework.security.oauth2.core.DelegatingOAuth2TokenValidator;
import org.springframework.security.oauth2.core.OAuth2Error;
import org.springframework.security.oauth2.core.OAuth2TokenValidator;
import org.springframework.security.oauth2.core.OAuth2TokenValidatorResult;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.oauth2.jwt.JwtValidators;
import org.springframework.security.oauth2.jwt.NimbusReactiveJwtDecoder;
import org.springframework.security.oauth2.jwt.ReactiveJwtDecoder;
import org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationToken;
import org.springframework.security.web.server.SecurityWebFilterChain;
import org.springframework.security.web.server.ServerAuthenticationEntryPoint;
import org.springframework.security.web.server.authorization.ServerAccessDeniedHandler;
import org.springframework.security.web.server.authorization.AuthorizationContext;
import org.springframework.web.server.ServerWebExchange;
import reactor.core.publisher.Mono;

import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;

/**
 * 网关安全：除白名单外要求有效 Bearer JWT（RS256, md-iam 签发）。
 * 认证只做"你是谁"；平台粗准入只做"你能不能进这个平台"，细粒度授权由下游各平台完成。
 */
@Configuration
@EnableWebFluxSecurity
@EnableConfigurationProperties(MdGatewayProperties.class)
public class GatewaySecurityConfig {

    @Bean
    public ReactiveJwtDecoder reactiveJwtDecoder(MdGatewayProperties props, TokenRevocationCache revocationCache) {
        NimbusReactiveJwtDecoder decoder = NimbusReactiveJwtDecoder.withJwkSetUri(props.getJwksUri()).build();
        if (props.getIssuer() != null && !props.getIssuer().isBlank()) {
            decoder.setJwtValidator(new DelegatingOAuth2TokenValidator<>(
                    JwtValidators.createDefaultWithIssuer(props.getIssuer()),
                    revocationValidator(revocationCache, props)));
        } else {
            decoder.setJwtValidator(revocationValidator(revocationCache, props));
        }
        return decoder;
    }

    /**
     * 已登出/已踢下线的票在这里就被否掉。
     *
     * <p>刻意挂在 decoder 的校验链上，而不是挂在 {@code platformAccess} 的授权判断里：
     * 校验链失败走的是 resource server 的 401（带 WWW-Authenticate），
     * 授权判断失败是 403。客户端需要能区分"这张票不能用了，去登录"和"你没这个权限"，
     * 前者要触发重新登录，后者不该。
     */
    private OAuth2TokenValidator<Jwt> revocationValidator(TokenRevocationCache cache, MdGatewayProperties props) {
        return jwt -> {
            if (!props.getRevocation().isEnabled()) {
                return OAuth2TokenValidatorResult.success();
            }
            if (cache.isRevoked(jwt.getId())) {
                return OAuth2TokenValidatorResult.failure(
                        new OAuth2Error("invalid_token", "令牌已失效，请重新登录", null));
            }
            Object version = jwt.getClaim("pv");
            boolean stale = cache.isPermissionStale(jwt.getSubject(),
                    version instanceof Number number ? number.intValue() : null);
            if (stale) {
                return OAuth2TokenValidatorResult.failure(
                        new OAuth2Error("invalid_token", "权限已变更，请重新登录", null));
            }
            return OAuth2TokenValidatorResult.success();
        };
    }

    @Bean
    public SecurityWebFilterChain securityWebFilterChain(ServerHttpSecurity http,
                                                         ReactiveJwtDecoder decoder,
                                                         MdGatewayProperties props) {
        ServerAuthenticationEntryPoint authenticationEntryPoint =
                (exchange, error) -> writeSecurityError(
                        exchange,
                        HttpStatus.UNAUTHORIZED,
                        "AUTHENTICATION_REQUIRED",
                        "未登录或登录已过期，请重新登录");
        ServerAccessDeniedHandler accessDeniedHandler =
                (exchange, error) -> writeSecurityError(
                        exchange,
                        HttpStatus.FORBIDDEN,
                        "PLATFORM_ACCESS_DENIED",
                        "无权限访问该平台，请联系管理员授权");
        http.csrf(ServerHttpSecurity.CsrfSpec::disable)
                .exceptionHandling(ex -> ex
                        .authenticationEntryPoint(authenticationEntryPoint)
                        .accessDeniedHandler(accessDeniedHandler))
                .authorizeExchange(ex -> ex
                        .pathMatchers(HttpMethod.OPTIONS).permitAll()
                        .pathMatchers(props.getPermitAll().toArray(new String[0])).permitAll()
                        .anyExchange().access(platformAccess(props)))
                .oauth2ResourceServer(o -> o
                        .authenticationEntryPoint(authenticationEntryPoint)
                        .accessDeniedHandler(accessDeniedHandler)
                        .jwt(jwt -> jwt.jwtDecoder(decoder)));
        return http.build();
    }

    private static Mono<Void> writeSecurityError(
            ServerWebExchange exchange,
            HttpStatus status,
            String code,
            String message) {
        String json = "{\"error\":\"" + message + "\",\"code\":\"" + code + "\"}";
        byte[] bytes = json.getBytes(StandardCharsets.UTF_8);
        exchange.getResponse().setStatusCode(status);
        exchange.getResponse().getHeaders().setContentType(MediaType.APPLICATION_JSON);
        DataBuffer buffer = exchange.getResponse().bufferFactory().wrap(bytes);
        return exchange.getResponse().writeWith(Mono.just(buffer));
    }

    /** 粗准入：按路径前缀解析平台编码，校验 JWT 的 platforms claim；SUPER_ADMIN 全局放行。 */
    private ReactiveAuthorizationManager<AuthorizationContext> platformAccess(MdGatewayProperties props) {
        return (authentication, context) -> authentication
                .cast(JwtAuthenticationToken.class)
                .map(auth -> new AuthorizationDecision(hasPlatformAccess(auth, props, context.getExchange())))
                .defaultIfEmpty(new AuthorizationDecision(false));
    }

    private boolean hasPlatformAccess(JwtAuthenticationToken auth, MdGatewayProperties props,
                                      ServerWebExchange exchange) {
        String platform = resolvePlatform(exchange.getRequest().getPath().value(), props.getPlatformPrefixes());
        if (platform == null) {
            return true;
        }
        Jwt jwt = auth.getToken();
        if ("SUPER_ADMIN".equals(jwt.getClaimAsString("role"))) {
            return true;
        }
        List<String> platforms = jwt.getClaimAsStringList("platforms");
        return platforms != null && platforms.contains(platform);
    }

    private String resolvePlatform(String path, Map<String, String> prefixes) {
        for (Map.Entry<String, String> entry : prefixes.entrySet()) {
            if (path.startsWith(entry.getKey())) {
                return entry.getValue();
            }
        }
        return null;
    }
}

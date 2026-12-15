package com.md.admin.security.webflux.config;

import com.md.admin.security.webflux.authority.PlatformAuthorityConverter;
import com.md.admin.security.webflux.web.ReactiveCurrentUserArgumentResolver;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.autoconfigure.AutoConfiguration;
import org.springframework.boot.autoconfigure.security.reactive.ReactiveSecurityAutoConfiguration;
import org.springframework.boot.autoconfigure.condition.ConditionalOnClass;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.autoconfigure.condition.ConditionalOnWebApplication;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.convert.converter.Converter;
import org.springframework.core.io.buffer.DataBuffer;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.security.authentication.AbstractAuthenticationToken;
import org.springframework.security.config.annotation.method.configuration.EnableReactiveMethodSecurity;
import org.springframework.security.config.annotation.web.reactive.EnableWebFluxSecurity;
import org.springframework.security.config.web.server.ServerHttpSecurity;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.oauth2.jwt.JwtValidators;
import org.springframework.security.oauth2.jwt.NimbusReactiveJwtDecoder;
import org.springframework.security.oauth2.jwt.ReactiveJwtDecoder;
import org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationToken;
import org.springframework.security.web.server.SecurityWebFilterChain;
import org.springframework.security.web.server.ServerAuthenticationEntryPoint;
import org.springframework.security.web.server.authorization.ServerAccessDeniedHandler;
import org.springframework.web.reactive.DispatcherHandler;
import org.springframework.web.server.ServerWebExchange;
import org.springframework.web.reactive.config.WebFluxConfigurer;
import org.springframework.web.reactive.result.method.annotation.ArgumentResolverConfigurer;
import reactor.core.publisher.Mono;

import java.nio.charset.StandardCharsets;

/**
 * md-iam JWT 的纯 WebFlux resource-server 自动配置。
 *
 * <p>本模块不依赖 Spring MVC，只注册响应式安全过滤链、响应式 JWT Decoder、
 * 响应式方法安全和 {@code @CurrentUser}。
 */
@AutoConfiguration(before = ReactiveSecurityAutoConfiguration.class)
@ConditionalOnWebApplication(type = ConditionalOnWebApplication.Type.REACTIVE)
@ConditionalOnClass({SecurityWebFilterChain.class, ReactiveJwtDecoder.class, DispatcherHandler.class})
@EnableConfigurationProperties(MdWebFluxSecurityProperties.class)
@EnableWebFluxSecurity
public class MdWebFluxSecurityAutoConfiguration {

    private static final Logger log =
            LoggerFactory.getLogger(MdWebFluxSecurityAutoConfiguration.class);

    @Bean
    @ConditionalOnMissingBean
    @ConditionalOnProperty(
            prefix = "md.security",
            name = "enabled",
            havingValue = "true",
            matchIfMissing = true)
    public ReactiveJwtDecoder mdWebFluxJwtDecoder(MdWebFluxSecurityProperties properties) {
        NimbusReactiveJwtDecoder decoder =
                NimbusReactiveJwtDecoder.withJwkSetUri(properties.jwksUri()).build();
        if (properties.issuer() != null && !properties.issuer().isBlank()) {
            decoder.setJwtValidator(JwtValidators.createDefaultWithIssuer(properties.issuer()));
        }
        return decoder;
    }

    @Bean
    @ConditionalOnMissingBean(SecurityWebFilterChain.class)
    @ConditionalOnProperty(
            prefix = "md.security",
            name = "enabled",
            havingValue = "true",
            matchIfMissing = true)
    public SecurityWebFilterChain mdWebFluxSecurityWebFilterChain(
            ServerHttpSecurity http,
            ReactiveJwtDecoder decoder,
            MdWebFluxSecurityProperties properties) {
        log.info("[md-security-webflux] 鉴权已启用 jwks={} issuer='{}' 平台={} 放行 {} 条",
                properties.jwksUri(), properties.issuer(),
                properties.platformCode().isBlank() ? "<未配置>" : properties.platformCode(),
                properties.permitAll().size());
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
                        "ACCESS_DENIED",
                        "无权限执行该操作");
        return http
                .csrf(ServerHttpSecurity.CsrfSpec::disable)
                .exceptionHandling(ex -> ex
                        .authenticationEntryPoint(authenticationEntryPoint)
                        .accessDeniedHandler(accessDeniedHandler))
                .authorizeExchange(exchange -> {
                    exchange.pathMatchers(HttpMethod.OPTIONS).permitAll();
                    if (!properties.permitAll().isEmpty()) {
                        exchange.pathMatchers(properties.permitAll().toArray(String[]::new)).permitAll();
                    }
                    exchange.anyExchange().authenticated();
                })
                .oauth2ResourceServer(resourceServer -> resourceServer.jwt(jwt -> jwt
                        .jwtDecoder(decoder)
                        .jwtAuthenticationConverter(jwtAuthenticationConverter(properties)))
                        .authenticationEntryPoint(authenticationEntryPoint)
                        .accessDeniedHandler(accessDeniedHandler))
                .build();
    }

    @Bean
    @ConditionalOnMissingBean(SecurityWebFilterChain.class)
    @ConditionalOnProperty(prefix = "md.security", name = "enabled", havingValue = "false")
    public SecurityWebFilterChain mdWebFluxPermitAllWebFilterChain(ServerHttpSecurity http) {
        log.warn("[md-security-webflux] md.security.enabled=false：所有请求放行，仅限本地调试");
        return http
                .csrf(ServerHttpSecurity.CsrfSpec::disable)
                .authorizeExchange(exchange -> exchange.anyExchange().permitAll())
                .build();
    }

    @Bean
    @ConditionalOnMissingBean
    public ReactiveCurrentUserArgumentResolver mdWebFluxCurrentUserArgumentResolver(
            MdWebFluxSecurityProperties properties) {
        return new ReactiveCurrentUserArgumentResolver(properties);
    }

    @Bean
    @ConditionalOnMissingBean(name = "mdWebFluxSecurityConfigurer")
    public WebFluxConfigurer mdWebFluxSecurityConfigurer(
            ReactiveCurrentUserArgumentResolver resolver) {
        return new WebFluxConfigurer() {
            @Override
            public void configureArgumentResolvers(ArgumentResolverConfigurer configurer) {
                configurer.addCustomResolver(resolver);
            }
        };
    }

    private static Converter<Jwt, Mono<AbstractAuthenticationToken>> jwtAuthenticationConverter(
            MdWebFluxSecurityProperties properties) {
        return jwt -> Mono.just(new JwtAuthenticationToken(
                jwt,
                PlatformAuthorityConverter.convert(jwt, properties),
                jwt.getClaimAsString("preferred_username")));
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

    @Configuration(proxyBeanMethods = false)
    @EnableReactiveMethodSecurity
    @ConditionalOnProperty(
            prefix = "md.security",
            name = "enabled",
            havingValue = "true",
            matchIfMissing = true)
    static class MethodSecurityConfiguration {
    }
}

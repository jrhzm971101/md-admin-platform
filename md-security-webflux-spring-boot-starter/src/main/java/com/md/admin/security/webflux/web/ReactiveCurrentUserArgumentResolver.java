package com.md.admin.security.webflux.web;

import com.md.admin.security.webflux.config.MdWebFluxSecurityProperties;
import org.springframework.core.MethodParameter;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationToken;
import org.springframework.web.reactive.BindingContext;
import org.springframework.web.reactive.result.method.HandlerMethodArgumentResolver;
import org.springframework.web.server.ServerWebExchange;
import reactor.core.publisher.Mono;

/** 从 WebFlux SecurityContext 注入 {@link CurrentUser}。 */
public class ReactiveCurrentUserArgumentResolver implements HandlerMethodArgumentResolver {

    private final MdWebFluxSecurityProperties properties;

    public ReactiveCurrentUserArgumentResolver(MdWebFluxSecurityProperties properties) {
        this.properties = properties;
    }

    @Override
    public boolean supportsParameter(MethodParameter parameter) {
        return parameter.hasParameterAnnotation(CurrentUser.class);
    }

    @Override
    public Mono<Object> resolveArgument(
            MethodParameter parameter,
            BindingContext bindingContext,
            ServerWebExchange exchange) {
        return exchange.getPrincipal()
                .cast(JwtAuthenticationToken.class)
                .map(JwtAuthenticationToken::getToken)
                .map(this::view)
                .cast(Object.class);
    }

    private CurrentUserView view(Jwt jwt) {
        return CurrentUserView.from(
                jwt,
                properties.platformCode(),
                properties.platformRoleClaim(),
                properties.platformRoleCodesClaim(),
                properties.platformPermissionClaim());
    }
}

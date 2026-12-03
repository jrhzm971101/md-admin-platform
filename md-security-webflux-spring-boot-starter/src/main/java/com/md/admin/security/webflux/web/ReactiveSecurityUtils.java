package com.md.admin.security.webflux.web;

import com.md.admin.security.webflux.config.MdWebFluxSecurityProperties;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.ReactiveSecurityContextHolder;
import org.springframework.security.core.context.SecurityContext;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationToken;
import reactor.core.publisher.Mono;

/** 响应式当前用户访问工具。 */
public final class ReactiveSecurityUtils {

    private ReactiveSecurityUtils() {
    }

    public static Mono<CurrentUserView> currentUser(MdWebFluxSecurityProperties properties) {
        return currentJwt().map(jwt -> CurrentUserView.from(
                jwt,
                properties.platformCode(),
                properties.platformRoleClaim(),
                properties.platformRoleCodesClaim(),
                properties.platformPermissionClaim()));
    }

    public static Mono<String> currentUserId() {
        return currentJwt().map(Jwt::getSubject);
    }

    public static Mono<Jwt> currentJwt() {
        return ReactiveSecurityContextHolder.getContext()
                .map(SecurityContext::getAuthentication)
                .map(Authentication::getPrincipal)
                .cast(Jwt.class);
    }
}

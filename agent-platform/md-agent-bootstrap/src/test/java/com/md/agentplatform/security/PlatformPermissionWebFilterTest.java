package com.md.agentplatform.security;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.md.agentplatform.server.dataaccess.DataRoleAccessService;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;
import org.springframework.mock.http.server.reactive.MockServerHttpRequest;
import org.springframework.mock.web.server.MockServerWebExchange;
import org.springframework.security.core.context.ReactiveSecurityContextHolder;
import org.springframework.security.core.context.SecurityContextImpl;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationToken;
import reactor.core.publisher.Mono;

import java.util.concurrent.atomic.AtomicBoolean;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class PlatformPermissionWebFilterTest {

    @Test
    void authorizedRequestIsNotTurnedIntoForbiddenWhenHandlerCompletesWithoutValue() {
        DataRoleAccessService authorization = mock(DataRoleAccessService.class);
        when(authorization.isSecurityEnabled()).thenReturn(true);
        Jwt jwt = Jwt.withTokenValue("token")
                .header("alg", "none")
                .subject("7")
                .claim("preferred_username", "admin")
                .build();
        when(authorization.hasPermission(jwt, "agent:use")).thenReturn(true);
        MockServerWebExchange exchange = MockServerWebExchange.from(
                MockServerHttpRequest.get("/agent-platform/api/traces")
                        .contextPath("/agent-platform")
                        .build());
        AtomicBoolean chainCalled = new AtomicBoolean();

        new PlatformPermissionWebFilter(authorization, new ObjectMapper())
                .filter(exchange, ignored -> {
                    chainCalled.set(true);
                    return Mono.empty();
                })
                .contextWrite(ReactiveSecurityContextHolder.withSecurityContext(
                        Mono.just(new SecurityContextImpl(new JwtAuthenticationToken(jwt)))))
                .block();

        assertThat(chainCalled).isTrue();
        assertThat(exchange.getResponse().getStatusCode()).isNull();
        verify(authorization).hasPermission(jwt, "agent:use");
    }

    @Test
    void createChecksAgentManagePermissionBehindConfiguredContextPath() {
        DataRoleAccessService authorization = mock(DataRoleAccessService.class);
        when(authorization.isSecurityEnabled()).thenReturn(true);
        Jwt jwt = Jwt.withTokenValue("token")
                .header("alg", "none")
                .subject("7")
                .claim("preferred_username", "viewer")
                .build();
        when(authorization.hasPermission(jwt, "agent:manage")).thenReturn(false);
        MockServerWebExchange exchange = MockServerWebExchange.from(
                MockServerHttpRequest.post("/agent-platform/api/agents")
                        .contextPath("/agent-platform")
                        .build());
        AtomicBoolean chainCalled = new AtomicBoolean();

        new PlatformPermissionWebFilter(authorization, new ObjectMapper())
                .filter(exchange, ignored -> {
                    chainCalled.set(true);
                    return Mono.empty();
                })
                .contextWrite(ReactiveSecurityContextHolder.withSecurityContext(
                        Mono.just(new SecurityContextImpl(new JwtAuthenticationToken(jwt)))))
                .block();

        assertThat(chainCalled).isFalse();
        assertThat(exchange.getResponse().getStatusCode()).isEqualTo(HttpStatus.FORBIDDEN);
        assertThat(exchange.getResponse().getBodyAsString().block()).contains("无权限执行该操作");
        assertThat(exchange.getResponse().getBodyAsString().block()).contains("agent:manage");
        verify(authorization).hasPermission(jwt, "agent:manage");
    }

    @Test
    void missingAuthenticationReturnsUnauthorizedJsonInsteadOfSystemError() {
        DataRoleAccessService authorization = mock(DataRoleAccessService.class);
        when(authorization.isSecurityEnabled()).thenReturn(true);
        MockServerWebExchange exchange = MockServerWebExchange.from(
                MockServerHttpRequest.get("/agent-platform/api/agents")
                        .contextPath("/agent-platform")
                        .build());
        AtomicBoolean chainCalled = new AtomicBoolean();

        new PlatformPermissionWebFilter(authorization, new ObjectMapper())
                .filter(exchange, ignored -> {
                    chainCalled.set(true);
                    return Mono.empty();
                })
                .block();

        assertThat(chainCalled).isFalse();
        assertThat(exchange.getResponse().getStatusCode()).isEqualTo(HttpStatus.UNAUTHORIZED);
        assertThat(exchange.getResponse().getBodyAsString().block())
                .contains("AUTHENTICATION_REQUIRED");
    }
}

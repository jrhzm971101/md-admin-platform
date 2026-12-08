package com.md.agentplatform.config;

import org.junit.jupiter.api.Test;
import org.springframework.mock.http.server.reactive.MockServerHttpRequest;
import org.springframework.mock.web.server.MockServerWebExchange;
import org.springframework.security.core.context.ReactiveSecurityContextHolder;
import org.springframework.security.core.context.SecurityContextImpl;
import org.springframework.security.authentication.TestingAuthenticationToken;
import reactor.core.publisher.Mono;

import java.util.concurrent.atomic.AtomicInteger;

import static org.assertj.core.api.Assertions.assertThat;

class ActorHeaderWebFilterTest {

    @Test
    void authenticatedRequestRunsFilterChainExactlyOnce() {
        TestingAuthenticationToken authentication = new TestingAuthenticationToken("admin", null);
        authentication.setAuthenticated(true);
        MockServerWebExchange exchange = MockServerWebExchange.from(
                MockServerHttpRequest.post("/api/agents/demo/chat").build());
        AtomicInteger calls = new AtomicInteger();

        new ActorHeaderWebFilter()
                .filter(exchange, ignored -> {
                    calls.incrementAndGet();
                    return Mono.empty();
                })
                .contextWrite(ReactiveSecurityContextHolder.withSecurityContext(
                        Mono.just(new SecurityContextImpl(authentication))))
                .block();

        assertThat(calls).hasValue(1);
    }

    @Test
    void unauthenticatedRequestRunsFilterChainExactlyOnce() {
        MockServerWebExchange exchange = MockServerWebExchange.from(
                MockServerHttpRequest.get("/actuator/health").build());
        AtomicInteger calls = new AtomicInteger();

        new ActorHeaderWebFilter()
                .filter(exchange, ignored -> {
                    calls.incrementAndGet();
                    return Mono.empty();
                })
                .block();

        assertThat(calls).hasValue(1);
    }
}

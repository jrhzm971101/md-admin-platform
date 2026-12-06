package com.md.admin.gateway.config;

import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;
import org.springframework.mock.http.server.reactive.MockServerHttpRequest;
import org.springframework.mock.web.server.MockServerWebExchange;
import reactor.core.publisher.Mono;

import java.util.concurrent.atomic.AtomicBoolean;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ManagementPathGuardWebFilterTest {

    private final ManagementPathGuardWebFilter filter = new ManagementPathGuardWebFilter();

    @Test
    void blocksPlatformMetricsFromPublicGateway() {
        MockServerWebExchange exchange = MockServerWebExchange.from(
                MockServerHttpRequest.get("/agent-platform/actuator/prometheus").build());
        AtomicBoolean delegated = new AtomicBoolean();

        filter.filter(exchange, ignored -> {
            delegated.set(true);
            return Mono.empty();
        }).block();

        assertFalse(delegated.get());
        assertEquals(HttpStatus.NOT_FOUND, exchange.getResponse().getStatusCode());
    }

    @Test
    void allowsHealthProbePaths() {
        MockServerWebExchange exchange = MockServerWebExchange.from(
                MockServerHttpRequest.get(
                        "/agent-platform/actuator/health/readiness").build());
        AtomicBoolean delegated = new AtomicBoolean();

        filter.filter(exchange, ignored -> {
            delegated.set(true);
            return Mono.empty();
        }).block();

        assertTrue(delegated.get());
    }
}

package com.md.admin.observability.webflux;

import com.md.admin.common.core.web.RequestIdentity;
import org.junit.jupiter.api.Test;
import org.springframework.mock.http.server.reactive.MockServerHttpRequest;
import org.springframework.mock.web.server.MockServerWebExchange;
import reactor.core.publisher.Mono;
import reactor.core.scheduler.Schedulers;

import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.assertEquals;

class RequestContextWebFilterTest {

    @Test
    void propagatesOneRequestIdToHeadersAndReactorContext() {
        MockServerWebExchange exchange = MockServerWebExchange.from(
                MockServerHttpRequest.get("/test")
                        .header(RequestIdentity.HEADER, "REQ-12345678")
                        .header(RequestIdentity.TRACE_HEADER, "TRC-12345678")
                        .build());
        RequestContextWebFilter filter = new RequestContextWebFilter();

        filter.filter(exchange, filtered -> Mono.deferContextual(context -> {
                    assertEquals("req-12345678",
                            filtered.getRequest().getHeaders().getFirst(RequestIdentity.HEADER));
                    assertEquals("req-12345678",
                            context.get(RequestIdentity.CONTEXT_KEY));
                    assertEquals("trc-12345678",
                            filtered.getRequest().getHeaders().getFirst(RequestIdentity.TRACE_HEADER));
                    assertEquals("trc-12345678",
                            context.get(RequestIdentity.TRACE_CONTEXT_KEY));
                    return Mono.empty();
                })).block();

        exchange.getResponse().setComplete().block();
        assertEquals("req-12345678",
                exchange.getResponse().getHeaders().getFirst(RequestIdentity.HEADER));
        assertEquals("trc-12345678",
                exchange.getResponse().getHeaders().getFirst(RequestIdentity.TRACE_HEADER));
    }

    @Test
    void propagatesRequestIdFromReactorContextIntoMdcOnBoundedElastic() {
        new RequestContextAutoConfiguration().enableReactorContextPropagation();
        MockServerWebExchange exchange = MockServerWebExchange.from(
                MockServerHttpRequest.get("/async")
                        .header(RequestIdentity.HEADER, "req-abcdefgh")
                        .header(RequestIdentity.TRACE_HEADER, "trc-abcdefgh")
                        .build());
        RequestContextWebFilter filter = new RequestContextWebFilter();
        AtomicReference<String> observed = new AtomicReference<>();
        AtomicReference<String> observedTrace = new AtomicReference<>();

        filter.filter(exchange, filtered -> Mono.fromCallable(
                        () -> java.util.List.of(
                                org.slf4j.MDC.get(RequestIdentity.MDC_KEY),
                                org.slf4j.MDC.get(RequestIdentity.TRACE_MDC_KEY)))
                .subscribeOn(Schedulers.boundedElastic())
                .doOnNext(values -> {
                    observed.set(values.get(0));
                    observedTrace.set(values.get(1));
                })
                .then()).block();

        assertEquals("req-abcdefgh", observed.get());
        assertEquals("trc-abcdefgh", observedTrace.get());
    }

    @Test
    void generatesStructuredRequestAndTraceIdsWhenHeadersAreMissing() {
        MockServerWebExchange exchange = MockServerWebExchange.from(
                MockServerHttpRequest.get("/generated").build());
        RequestContextWebFilter filter = new RequestContextWebFilter();

        filter.filter(exchange, filtered -> Mono.deferContextual(context -> {
                    assertEquals(
                            context.get(RequestIdentity.CONTEXT_KEY),
                            filtered.getRequest().getHeaders().getFirst(RequestIdentity.HEADER));
                    assertEquals(
                            context.get(RequestIdentity.TRACE_CONTEXT_KEY),
                            filtered.getRequest().getHeaders().getFirst(RequestIdentity.TRACE_HEADER));
                    return Mono.empty();
                })).block();

        exchange.getResponse().setComplete().block();
        String requestId = exchange.getResponse().getHeaders().getFirst(RequestIdentity.HEADER);
        String traceId = exchange.getResponse().getHeaders().getFirst(RequestIdentity.TRACE_HEADER);
        org.junit.jupiter.api.Assertions.assertTrue(requestId.startsWith("req-"));
        org.junit.jupiter.api.Assertions.assertTrue(traceId.startsWith("trc-"));
    }
}

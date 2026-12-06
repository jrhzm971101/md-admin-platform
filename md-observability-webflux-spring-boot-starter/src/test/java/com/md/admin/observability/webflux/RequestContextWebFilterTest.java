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
                        .build());
        RequestContextWebFilter filter = new RequestContextWebFilter();

        filter.filter(exchange, filtered -> Mono.deferContextual(context -> {
                    assertEquals("req-12345678",
                            filtered.getRequest().getHeaders().getFirst(RequestIdentity.HEADER));
                    assertEquals("req-12345678",
                            context.get(RequestIdentity.CONTEXT_KEY));
                    return Mono.empty();
                })).block();

        exchange.getResponse().setComplete().block();
        assertEquals("req-12345678",
                exchange.getResponse().getHeaders().getFirst(RequestIdentity.HEADER));
    }

    @Test
    void propagatesRequestIdFromReactorContextIntoMdcOnBoundedElastic() {
        new RequestContextAutoConfiguration().enableReactorContextPropagation();
        MockServerWebExchange exchange = MockServerWebExchange.from(
                MockServerHttpRequest.get("/async")
                        .header(RequestIdentity.HEADER, "req-abcdefgh")
                        .build());
        RequestContextWebFilter filter = new RequestContextWebFilter();
        AtomicReference<String> observed = new AtomicReference<>();

        filter.filter(exchange, filtered -> Mono.fromCallable(
                        () -> org.slf4j.MDC.get(RequestIdentity.MDC_KEY))
                .subscribeOn(Schedulers.boundedElastic())
                .doOnNext(observed::set)
                .then()).block();

        assertEquals("req-abcdefgh", observed.get());
    }
}

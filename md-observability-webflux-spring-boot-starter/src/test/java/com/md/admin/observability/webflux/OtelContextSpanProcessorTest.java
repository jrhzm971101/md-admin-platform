package com.md.admin.observability.webflux;

import com.md.admin.common.core.web.RequestIdentity;
import io.opentelemetry.api.common.AttributeKey;
import io.opentelemetry.context.Context;
import io.opentelemetry.sdk.trace.ReadWriteSpan;
import io.opentelemetry.sdk.trace.SpanProcessor;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.slf4j.MDC;

import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;

class OtelContextSpanProcessorTest {

    @AfterEach
    void clearMdc() {
        MDC.clear();
    }

    @Test
    void copiesBusinessCorrelationIdsToStandardSpanAttributes() {
        MDC.put(RequestIdentity.MDC_KEY, "req-business");
        MDC.put(RequestIdentity.TRACE_MDC_KEY, "trc-business");
        MDC.put(RequestIdentity.RUN_MDC_KEY, "run-business");
        MDC.put(RequestIdentity.AGENT_MDC_KEY, "agent-a");

        SpanProcessor processor = new RequestContextAutoConfiguration()
                .mdOtelContextSpanProcessor();
        ReadWriteSpan span = mock(ReadWriteSpan.class);

        processor.onStart(Context.root(), span);

        verify(span).setAttribute(AttributeKey.stringKey("md.request_id"), "req-business");
        verify(span).setAttribute(
                AttributeKey.stringKey("md.correlation_trace_id"), "trc-business");
        verify(span).setAttribute(AttributeKey.stringKey("md.run_id"), "run-business");
        verify(span).setAttribute(AttributeKey.stringKey("md.agent_name"), "agent-a");
    }
}

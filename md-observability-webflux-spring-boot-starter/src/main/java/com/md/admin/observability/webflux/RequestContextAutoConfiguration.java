package com.md.admin.observability.webflux;

import com.md.admin.common.core.web.RequestIdentity;
import io.micrometer.context.ContextRegistry;
import io.opentelemetry.api.common.AttributeKey;
import io.opentelemetry.context.Context;
import io.opentelemetry.sdk.trace.ReadWriteSpan;
import io.opentelemetry.sdk.trace.ReadableSpan;
import io.opentelemetry.sdk.trace.SpanProcessor;
import jakarta.annotation.PostConstruct;
import org.slf4j.MDC;
import org.springframework.boot.autoconfigure.AutoConfiguration;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.boot.autoconfigure.condition.ConditionalOnWebApplication;
import org.springframework.context.annotation.Bean;
import reactor.core.publisher.Hooks;

@AutoConfiguration
public class RequestContextAutoConfiguration {

    @PostConstruct
    void enableReactorContextPropagation() {
        ContextRegistry registry = ContextRegistry.getInstance();
        registerMdcAccessor(registry, RequestIdentity.MDC_KEY);
        registerMdcAccessor(registry, RequestIdentity.TRACE_MDC_KEY);
        Hooks.enableAutomaticContextPropagation();
    }

    private static void registerMdcAccessor(ContextRegistry registry, String key) {
        boolean registered = registry.getThreadLocalAccessors().stream()
                .anyMatch(accessor -> key.equals(accessor.key()));
        if (!registered) {
            registry.registerThreadLocalAccessor(
                    key,
                    () -> MDC.get(key),
                    value -> {
                        if (value == null || value.isBlank()) {
                            MDC.remove(key);
                        } else {
                            MDC.put(key, value);
                        }
                    },
                    () -> MDC.remove(key));
        }
    }

    @Bean
    @ConditionalOnMissingBean
    public MdcTaskDecorator mdcTaskDecorator() {
        return new MdcTaskDecorator();
    }

    @Bean
    @ConditionalOnMissingBean
    @ConditionalOnWebApplication(type = ConditionalOnWebApplication.Type.REACTIVE)
    public RequestContextWebFilter requestContextWebFilter() {
        return new RequestContextWebFilter();
    }

    /**
     * 把现有业务关联键复制到标准 OTel Span，避免只有页面上的 trc/runId 却无法在 Trace 后端关联。
     *
     * <p>业务可读链路 ID 使用 {@code correlationTraceId}，标准 W3C traceId 仍由 Micrometer
     * Tracing 写入 {@code traceId}，两套 ID 不互相覆盖。
     */
    @Bean
    @ConditionalOnMissingBean(name = "mdOtelContextSpanProcessor")
    public SpanProcessor mdOtelContextSpanProcessor() {
        return new SpanProcessor() {
            @Override
            public void onStart(Context parentContext, ReadWriteSpan span) {
                put(span, "md.request_id", RequestIdentity.MDC_KEY);
                put(span, "md.correlation_trace_id", RequestIdentity.TRACE_MDC_KEY);
                put(span, "md.run_id", RequestIdentity.RUN_MDC_KEY);
                put(span, "md.agent_name", RequestIdentity.AGENT_MDC_KEY);
            }

            @Override
            public boolean isStartRequired() {
                return true;
            }

            @Override
            public void onEnd(ReadableSpan span) {
            }

            @Override
            public boolean isEndRequired() {
                return false;
            }
        };
    }

    private static void put(ReadWriteSpan span, String attribute, String mdcKey) {
        String value = MDC.get(mdcKey);
        if (value != null && !value.isBlank()) {
            span.setAttribute(AttributeKey.stringKey(attribute), value);
        }
    }
}

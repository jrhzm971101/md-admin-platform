package com.md.admin.observability.webflux;

import com.md.admin.common.core.web.RequestIdentity;
import io.micrometer.context.ContextRegistry;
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
}

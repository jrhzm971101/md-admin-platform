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
        boolean registered = registry.getThreadLocalAccessors().stream()
                .anyMatch(accessor -> RequestIdentity.MDC_KEY.equals(accessor.key()));
        if (!registered) {
            registry.registerThreadLocalAccessor(
                    RequestIdentity.MDC_KEY,
                    () -> MDC.get(RequestIdentity.MDC_KEY),
                    value -> {
                        if (value == null || value.isBlank()) {
                            MDC.remove(RequestIdentity.MDC_KEY);
                        } else {
                            MDC.put(RequestIdentity.MDC_KEY, value);
                        }
                    },
                    () -> MDC.remove(RequestIdentity.MDC_KEY));
        }
        Hooks.enableAutomaticContextPropagation();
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

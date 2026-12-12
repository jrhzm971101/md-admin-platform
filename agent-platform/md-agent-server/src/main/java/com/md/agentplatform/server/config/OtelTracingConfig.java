package com.md.agentplatform.server.config;

import io.agentscope.core.tracing.OtelTracingMiddleware;
import io.opentelemetry.api.OpenTelemetry;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/**
 * AgentScope 官方 OTel Middleware 只负责生成 Agent/Model/Tool Span。
 * SDK、采样、Exporter 和 Collector 地址仍由 Spring Boot 的 Micrometer Tracing 统一管理。
 */
@Configuration(proxyBeanMethods = false)
public class OtelTracingConfig {

    @Bean
    @ConditionalOnMissingBean
    public OtelTracingMiddleware otelTracingMiddleware(
            ObjectProvider<OpenTelemetry> openTelemetryProvider) {
        return new OtelTracingMiddleware(
                openTelemetryProvider.getIfAvailable(OpenTelemetry::noop));
    }
}

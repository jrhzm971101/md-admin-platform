package com.md.agentplatform.server.config;

import com.md.admin.observability.webflux.MdcTaskDecorator;
import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.MeterRegistry;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.scheduling.annotation.EnableScheduling;
import org.springframework.scheduling.concurrent.ThreadPoolTaskExecutor;

import java.util.concurrent.RejectedExecutionException;

/** 运营事实采集使用独立的有界单线程队列，失败和饱和都不能阻塞真实调用。 */
@Configuration
@EnableScheduling
public class AnalyticsConfig {

    @Bean("analyticsTelemetryExecutor")
    public ThreadPoolTaskExecutor analyticsTelemetryExecutor(
            AnalyticsProperties properties,
            MdcTaskDecorator mdcTaskDecorator,
            MeterRegistry meterRegistry) {
        ThreadPoolTaskExecutor executor = new ThreadPoolTaskExecutor();
        executor.setCorePoolSize(1);
        executor.setMaxPoolSize(1);
        executor.setQueueCapacity(properties.getQueueCapacity());
        executor.setThreadNamePrefix("analytics-fact-");
        executor.setTaskDecorator(mdcTaskDecorator);
        executor.setWaitForTasksToCompleteOnShutdown(true);
        executor.setAwaitTerminationSeconds(10);
        Counter dropped = Counter.builder("agent.analytics.facts.dropped")
                .description("Analytics facts rejected because the telemetry queue is full")
                .register(meterRegistry);
        executor.setRejectedExecutionHandler((task, pool) -> {
            dropped.increment();
            throw new RejectedExecutionException(
                    "analytics telemetry queue saturated: queue=" + pool.getQueue().size());
        });
        executor.initialize();
        return executor;
    }
}

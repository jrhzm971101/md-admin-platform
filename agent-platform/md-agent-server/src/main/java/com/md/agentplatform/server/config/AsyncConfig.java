package com.md.agentplatform.server.config;

import com.md.admin.observability.webflux.MdcTaskDecorator;
import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.Gauge;
import io.micrometer.core.instrument.MeterRegistry;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.scheduling.concurrent.ThreadPoolTaskExecutor;

import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ThreadPoolExecutor;

/**
 * 异步执行器。用于消息路由 / 流式回复等耗时处理，避免阻塞平台 WS 回调线程。
 */
@Configuration
public class AsyncConfig {

    private final MeterRegistry meterRegistry;
    private final MdcTaskDecorator mdcTaskDecorator;
    private final PlatformRuntimeProperties runtimeProperties;

    public AsyncConfig(MeterRegistry meterRegistry, MdcTaskDecorator mdcTaskDecorator,
                       PlatformRuntimeProperties runtimeProperties) {
        this.meterRegistry = meterRegistry;
        this.mdcTaskDecorator = mdcTaskDecorator;
        this.runtimeProperties = runtimeProperties;
    }

    @Bean("agentExecutor")
    public ThreadPoolTaskExecutor agentExecutor() {
        ThreadPoolTaskExecutor executor = new ThreadPoolTaskExecutor();
        PlatformRuntimeProperties.Async async = runtimeProperties.getAsync();
        executor.setCorePoolSize(async.getCorePoolSize());
        executor.setMaxPoolSize(async.getMaxPoolSize());
        executor.setQueueCapacity(async.getQueueCapacity());
        executor.setThreadNamePrefix("agent-");
        executor.setTaskDecorator(mdcTaskDecorator);
        Counter rejected = Counter.builder("agent.executor.rejected.tasks")
                .description("Tasks rejected because the agent executor is saturated")
                .register(meterRegistry);
        executor.setRejectedExecutionHandler((task, pool) -> {
            rejected.increment();
            throw new RejectedExecutionException(
                    "agentExecutor saturated: active=" + pool.getActiveCount()
                            + ", queue=" + pool.getQueue().size());
        });
        executor.initialize();

        ThreadPoolExecutor pool = executor.getThreadPoolExecutor();
        Gauge.builder("agent.executor.active", () -> (double) pool.getActiveCount())
                .description("Active agent executor threads")
                .register(meterRegistry);
        Gauge.builder("agent.executor.queue.depth", () -> (double) pool.getQueue().size())
                .description("Queued agent tasks")
                .register(meterRegistry);
        Gauge.builder("agent.executor.pool.size", () -> (double) pool.getPoolSize())
                .description("Agent executor pool size")
                .register(meterRegistry);
        Gauge.builder("agent.executor.completed.tasks",
                        () -> (double) pool.getCompletedTaskCount())
                .description("Completed agent tasks")
                .register(meterRegistry);
        Gauge.builder("agent.executor.submitted.tasks", () -> (double) pool.getTaskCount())
                .description("Submitted agent tasks")
                .register(meterRegistry);
        Gauge.builder("agent.executor.queue.capacity", () -> (double) async.getQueueCapacity())
                .description("Configured agent executor queue capacity")
                .register(meterRegistry);
        return executor;
    }
}

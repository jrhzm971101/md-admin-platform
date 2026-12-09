package com.md.agentplatform.server.config;

import com.md.admin.observability.webflux.MdcTaskDecorator;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import org.junit.jupiter.api.Test;
import org.slf4j.MDC;
import org.springframework.scheduling.concurrent.ThreadPoolTaskExecutor;

import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class AsyncConfigTest {

    @Test
    void executorPublishesCapacityMetricsAndPropagatesMdc() throws Exception {
        SimpleMeterRegistry meterRegistry = new SimpleMeterRegistry();
        AsyncConfig config = new AsyncConfig(
                meterRegistry, new MdcTaskDecorator(), new PlatformRuntimeProperties());
        ThreadPoolTaskExecutor executor = config.agentExecutor();
        CountDownLatch done = new CountDownLatch(1);
        AtomicReference<String> observed = new AtomicReference<>();

        MDC.put("requestId", "req-12345678");
        try {
            executor.execute(() -> {
                observed.set(MDC.get("requestId"));
                done.countDown();
            });
            assertTrue(done.await(2, TimeUnit.SECONDS));
        } finally {
            MDC.clear();
            executor.shutdown();
        }

        assertEquals("req-12345678", observed.get());
        assertEquals(1000.0,
                meterRegistry.get("agent.executor.queue.capacity").gauge().value());
        assertTrue(meterRegistry.get("agent.executor.submitted.tasks").gauge().value() >= 1);
    }
}

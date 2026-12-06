package com.md.admin.observability.webflux;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.slf4j.MDC;

import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

class MdcTaskDecoratorTest {

    @AfterEach
    void clearMdc() {
        MDC.clear();
    }

    @Test
    void copiesAndRestoresMdcAcrossExecutorThreads() throws Exception {
        MDC.put("requestId", "req-12345678");
        MdcTaskDecorator decorator = new MdcTaskDecorator();
        AtomicReference<String> observed = new AtomicReference<>();

        Thread worker = new Thread(decorator.decorate(() -> observed.set(MDC.get("requestId"))));
        worker.start();
        worker.join();

        assertEquals("req-12345678", observed.get());
        assertEquals("req-12345678", MDC.get("requestId"));
    }

    @Test
    void doesNotLeakCallerContextIntoCleanWorker() throws Exception {
        MdcTaskDecorator decorator = new MdcTaskDecorator();
        AtomicReference<String> observed = new AtomicReference<>("unset");
        AtomicReference<String> restored = new AtomicReference<>();
        ExecutorService worker = Executors.newSingleThreadExecutor();

        try {
            worker.submit(() -> MDC.put("requestId", "worker-owned")).get();
            worker.submit(decorator.decorate(() -> observed.set(MDC.get("requestId")))).get();
            worker.submit(() -> restored.set(MDC.get("requestId"))).get();
        } finally {
            worker.shutdownNow();
        }

        assertNull(observed.get(), "调用线程没有 requestId 时，任务里也不应继承上一个任务的值");
        assertEquals("worker-owned", restored.get(), "任务结束后应恢复工作线程原有 MDC");
    }
}

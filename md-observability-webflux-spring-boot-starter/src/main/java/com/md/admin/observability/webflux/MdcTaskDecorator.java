package com.md.admin.observability.webflux;

import org.slf4j.MDC;
import org.springframework.core.task.TaskDecorator;

import java.util.Map;
import java.util.concurrent.Callable;
import java.util.function.Supplier;

/**
 * 把提交任务时的 MDC 复制到执行线程，并在任务结束后恢复执行线程原有 MDC。
 */
public class MdcTaskDecorator implements TaskDecorator {

    @Override
    public Runnable decorate(Runnable runnable) {
        Map<String, String> context = copyContext();
        return () -> runWithContext(context, runnable);
    }

    public <T> Supplier<T> wrapSupplier(Supplier<T> supplier) {
        Map<String, String> context = copyContext();
        return () -> withContext(context, supplier::get);
    }

    public <T> Callable<T> wrapCallable(Callable<T> callable) {
        Map<String, String> context = copyContext();
        return () -> withContext(context, callable);
    }

    private static <T> T withContext(Map<String, String> context, Callable<T> callable) {
        Map<String, String> previous = copyContext();
        setContext(context);
        try {
            return callable.call();
        } catch (RuntimeException e) {
            throw e;
        } catch (Exception e) {
            throw new IllegalStateException(e);
        } finally {
            setContext(previous);
        }
    }

    private static void runWithContext(Map<String, String> context, Runnable runnable) {
        Map<String, String> previous = copyContext();
        setContext(context);
        try {
            runnable.run();
        } finally {
            setContext(previous);
        }
    }

    private static Map<String, String> copyContext() {
        Map<String, String> context = MDC.getCopyOfContextMap();
        return context == null ? Map.of() : Map.copyOf(context);
    }

    private static void setContext(Map<String, String> context) {
        if (context.isEmpty()) {
            MDC.clear();
        } else {
            MDC.setContextMap(context);
        }
    }
}

package com.md.admin.common.core.web;

import java.util.Locale;
import java.util.regex.Pattern;

/**
 * 跨 HTTP、日志和异步任务传递的请求标识。
 *
 * <p>只接受长度为 8～128 的安全字符，防止外部请求头把换行、空格等内容注入日志。
 * 新生成的值使用 {@link StructuredId}，旧 UUID 和旧自定义值仍可继续读取。
 */
public final class RequestIdentity {

    public static final String HEADER = "X-Request-ID";
    public static final String TRACE_HEADER = "X-Trace-ID";
    public static final String REQUEST_ID_PREFIX = "req";
    public static final String TRACE_ID_PREFIX = "trc";

    /** Reactor Context 与日志 MDC 使用同一个键，便于排查和测试。 */
    public static final String CONTEXT_KEY = RequestIdentity.class.getName() + ".requestId";
    public static final String MDC_KEY = "requestId";
    public static final String TRACE_CONTEXT_KEY = RequestIdentity.class.getName() + ".traceId";
    /**
     * 业务可读链路 ID 使用独立 MDC 键，避免覆盖 Micrometer Tracing 写入的标准 OTel
     * {@code traceId/spanId}。
     */
    public static final String TRACE_MDC_KEY = "correlationTraceId";
    public static final String RUN_MDC_KEY = "runId";
    public static final String AGENT_MDC_KEY = "agentName";

    private static final Pattern SAFE_VALUE =
            Pattern.compile("[A-Za-z0-9][A-Za-z0-9._:+\\-]{7,127}");

    private RequestIdentity() {
    }

    public static String resolve(String candidate) {
        return resolve(candidate, REQUEST_ID_PREFIX, "svc", "web", "http");
    }

    public static String resolveTrace(String candidate) {
        return resolve(candidate, TRACE_ID_PREFIX, "svc", "web", "http");
    }

    private static String resolve(
            String candidate,
            String kind,
            String origin,
            String scope,
            String method) {
        if (candidate == null) {
            return StructuredId.create(kind, origin, scope, method);
        }
        String normalized = candidate.trim().toLowerCase(Locale.ROOT);
        return SAFE_VALUE.matcher(normalized).matches()
                ? normalized
                : StructuredId.create(kind, origin, scope, method);
    }

    public static String newValue() {
        return resolve(null);
    }

    public static String newTraceValue() {
        return resolveTrace(null);
    }
}

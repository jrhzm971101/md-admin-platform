package com.md.admin.common.core.web;

import java.util.Locale;
import java.util.UUID;
import java.util.regex.Pattern;

/**
 * 跨 HTTP、日志和异步任务传递的请求标识。
 *
 * <p>只接受长度为 8～128 的安全字符，防止外部请求头把换行、空格等内容注入日志。
 * 缺失或非法值统一生成 UUID；调用方不需要自行判断。
 */
public final class RequestIdentity {

    public static final String HEADER = "X-Request-ID";

    /** Reactor Context 与日志 MDC 使用同一个键，便于排查和测试。 */
    public static final String CONTEXT_KEY = RequestIdentity.class.getName() + ".requestId";
    public static final String MDC_KEY = "requestId";

    private static final Pattern SAFE_VALUE =
            Pattern.compile("[A-Za-z0-9][A-Za-z0-9._:-]{7,127}");

    private RequestIdentity() {
    }

    public static String resolve(String candidate) {
        if (candidate == null) {
            return newValue();
        }
        String normalized = candidate.trim().toLowerCase(Locale.ROOT);
        return SAFE_VALUE.matcher(normalized).matches() ? normalized : newValue();
    }

    public static String newValue() {
        return UUID.randomUUID().toString();
    }
}

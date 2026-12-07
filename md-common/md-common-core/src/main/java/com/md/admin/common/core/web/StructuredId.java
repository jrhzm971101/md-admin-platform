package com.md.admin.common.core.web;

import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.Locale;
import java.util.UUID;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 可人工识别、可解析时间且仍保持高随机性的内部 ID 格式。
 *
 * <pre>
 * {kind}-{yyyyMMdd}t{HHmmssSSS}{offset}-{origin}-{scope}-{method}-{random}
 * 例：req-20261207t184512123+0800-edge-agent-get-01af4f68ac4f4aa9
 * </pre>
 *
 * <p>kind 用于一眼区分 ID 类型；时间带毫秒与偏移量；origin/scope/method 让入口日志
 * 不查表也能判断来源、业务域和请求方法；最后一段随机数负责并发唯一性。
 */
public final class StructuredId {

    private static final DateTimeFormatter TIMESTAMP =
            DateTimeFormatter.ofPattern("yyyyMMdd't'HHmmssSSSXX", Locale.ROOT)
                    .withZone(ZoneId.systemDefault());
    private static final DateTimeFormatter TIMESTAMP_PARSER =
            DateTimeFormatter.ofPattern("yyyyMMdd't'HHmmssSSSXX", Locale.ROOT);
    private static final Pattern TIMESTAMP_SEGMENT =
            Pattern.compile("(\\d{8}t\\d{9}[+-]\\d{4})");

    private StructuredId() {
    }

    public static String create(String kind, String origin, String scope, String method) {
        return create(kind, Instant.now(), origin, scope, method, 16);
    }

    public static String create(
            String kind,
            Instant instant,
            String origin,
            String scope,
            String method,
            int randomLength) {
        return String.join("-",
                segment(kind),
                timestamp(instant),
                segment(origin),
                segment(scope),
                segment(method),
                randomHex(randomLength));
    }

    public static String timestamp(Instant instant) {
        return TIMESTAMP.format(instant == null ? Instant.now() : instant)
                .toLowerCase(Locale.ROOT);
    }

    /**
     * 从结构化 ID 中提取时间；没有合法时间段的旧 ID 返回 {@code null}。
     */
    public static Instant parseTimestamp(String id) {
        if (id == null || id.isBlank()) {
            return null;
        }
        Matcher matcher = TIMESTAMP_SEGMENT.matcher(id);
        if (!matcher.find()) {
            return null;
        }
        try {
            return OffsetDateTime.parse(matcher.group(1), TIMESTAMP_PARSER).toInstant();
        } catch (RuntimeException ignored) {
            return null;
        }
    }

    public static String randomHex(int length) {
        String raw = UUID.randomUUID().toString().replace("-", "");
        int safeLength = Math.max(8, Math.min(length, raw.length()));
        return raw.substring(0, safeLength);
    }

    private static String segment(String value) {
        String normalized = value == null
                ? "na"
                : value.trim().toLowerCase(Locale.ROOT)
                        .replaceAll("[^a-z0-9]+", "-")
                        .replaceAll("^-+|-+$", "");
        if (normalized.isEmpty()) {
            normalized = "na";
        }
        return normalized.length() <= 16 ? normalized : normalized.substring(0, 16);
    }
}

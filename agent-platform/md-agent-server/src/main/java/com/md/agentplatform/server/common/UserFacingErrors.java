package com.md.agentplatform.server.common;

import com.md.agentplatform.server.runtime.AgentExecutionTimeoutException;
import org.springframework.web.server.ResponseStatusException;

import java.util.Locale;
import java.util.regex.Pattern;

/**
 * 把内部异常翻译成可以直接展示给用户的稳定文案。
 *
 * <p>异常类名、上游响应 body、主机名和堆栈只用于服务端日志；页面只接收这里的结果。
 */
public final class UserFacingErrors {

    private static final Pattern STATUS_401 = Pattern.compile("\\b401\\b");
    private static final Pattern STATUS_429 = Pattern.compile("\\b429\\b");
    private static final Pattern STATUS_5XX = Pattern.compile(
            "(?:http|status|error\\s*code|code)[^\\n]{0,16}\\b5\\d{2}\\b");

    private UserFacingErrors() {
    }

    public static String forAgentExecution(Throwable error) {
        return mapAiExecution(error, "执行失败，请稍后重试");
    }

    public static String forRagAnswer(Throwable error) {
        return mapAiExecution(error, "生成回答失败，请稍后重试");
    }

    private static String mapAiExecution(Throwable error, String fallback) {
        if (error == null) {
            return fallback;
        }
        for (Throwable current = error; current != null; current = current.getCause()) {
            if (current instanceof AgentExecutionTimeoutException timeout) {
                return timeout.getMessage();
            }
            if (current instanceof ResponseStatusException status) {
                String reason = status.getReason();
                if (reason != null && !reason.isBlank()) {
                    return reason.trim();
                }
                return switch (status.getStatusCode().value()) {
                    case 400 -> "请求参数有误，请检查后重试";
                    case 401 -> "登录状态已失效，请重新登录后再试";
                    case 403 -> "当前账号没有执行该操作的权限";
                    case 404 -> "请求的内容不存在或已被删除";
                    case 409 -> "数据已被修改，请刷新后重试";
                    case 429 -> "操作过于频繁，请稍后重试";
                    default -> status.getStatusCode().is5xxServerError()
                            ? "服务暂时不可用，请稍后重试" : fallback;
                };
            }
            if (current.getCause() == current) {
                break;
            }
        }

        String text = fingerprint(error);
        if (containsAny(text,
                "context_length_exceeded", "maximum context", "too many tokens",
                "context length", "上下文过长")) {
            return "当前对话内容过长，请开启新会话或缩短输入后重试";
        }
        if (containsAny(text,
                "rate limit", "rate_limit", "too many requests", "quota",
                "insufficient_quota", "throttl") || STATUS_429.matcher(text).find()) {
            return "模型调用过于频繁或额度不足，请稍后重试";
        }
        if (containsAny(text,
                "invalid api key", "incorrect api key", "unauthorized",
                "authentication failed", "authentication error") || STATUS_401.matcher(text).find()) {
            return "模型鉴权失败，请联系管理员检查模型配置";
        }
        if (containsAny(text,
                "failed to resolve", "unknownhost", "nodename nor servname",
                "transport error", "connection refused", "connection reset",
                "network is unreachable", "no route to host",
                "sse/ndjson stream failed", "stream failed",
                "模型连接失败", "连接失败")) {
            return "模型服务暂时不可达，请稍后重试";
        }
        if (containsAny(text, "timed out", "timeout", "deadline exceeded", "超时")) {
            return "请求处理超时，请稍后重试";
        }
        if (containsAny(text,
                "internal server error", "bad gateway", "service unavailable",
                "gateway timeout") || STATUS_5XX.matcher(text).find()) {
            return "模型服务暂时不可用，请稍后重试";
        }
        return fallback;
    }

    public static String forDocumentIngestion(Throwable error) {
        if (error == null) {
            return "文档处理失败，请重新上传后再试";
        }
        for (Throwable current = error; current != null; current = current.getCause()) {
            if (current instanceof OutOfMemoryError) {
                return "文件结构较复杂或页面过大，当前环境无法解析，请联系管理员";
            }
            if (current.getCause() == current) {
                break;
            }
        }

        String text = fingerprint(error);
        if (containsAny(text,
                "outofmemory", "java heap space", "cannot allocate memory")) {
            return "文件结构较复杂或页面过大，当前环境无法解析，请联系管理员";
        }
        if (containsAny(text,
                "password", "encrypted", "encrypted pdf", "密码", "加密")) {
            return "文件已加密，请上传未加密版本后重试";
        }
        if (containsAny(text,
                "malformed input", "unmappable characters", "invalid pdf",
                "expected xref", "failed to parse", "pdfbox", "unsupported encoding",
                "损坏", "格式不受支持", "编码")) {
            return "无法读取该文件，请确认文件未损坏、未加密且格式受支持";
        }
        if (containsAny(text, "timed out", "timeout", "deadline exceeded", "超时")) {
            return "文档处理超时，请稍后重试";
        }
        if (containsAny(text,
                "connection refused", "connection reset", "unknownhost",
                "connect timed out", "network is unreachable", "failed to resolve",
                "tos", "对象存储")) {
            return "读取文件失败，请稍后重试";
        }
        return "文档处理失败，请重新上传后再试";
    }

    private static String fingerprint(Throwable error) {
        StringBuilder text = new StringBuilder();
        int depth = 0;
        for (Throwable current = error;
             current != null && depth < 8;
             current = current.getCause(), depth++) {
            if (text.length() > 0) {
                text.append(' ');
            }
            text.append(current.getClass().getName());
            if (current.getMessage() != null) {
                text.append(' ').append(current.getMessage());
            }
            if (current.getCause() == current) {
                break;
            }
        }
        return text.toString().toLowerCase(Locale.ROOT);
    }

    private static boolean containsAny(String text, String... needles) {
        for (String needle : needles) {
            if (text.contains(needle)) {
                return true;
            }
        }
        return false;
    }
}

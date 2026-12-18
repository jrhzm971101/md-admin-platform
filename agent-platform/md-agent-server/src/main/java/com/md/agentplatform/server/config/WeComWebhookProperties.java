package com.md.agentplatform.server.config;


import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.stereotype.Component;

import java.net.URI;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * 企业微信「群机器人」Webhook 推送配置。
 *
 * <p>注意这和 {@code agent-platform.messaging.bots} 下的智能机器人是<b>两套独立通道</b>：
 * <ul>
 *   <li>智能机器人：WebSocket 长连接，只能发 markdown，<b>不能 @ 人</b>（见 WorkWxSendMsgTool）</li>
 *   <li>群机器人（本配置）：HTTP Webhook 推送，text 消息可用 {@code mentioned_list} /
 *       {@code mentioned_mobile_list} 真正 @ 到人，markdown 消息可在正文写 {@code <@userid>}</li>
 * </ul>
 *
 * <pre>
 * agent-platform:
 *   messaging:
 *     wecom-webhook:
 *       api-url: https://qyapi.weixin.qq.com/cgi-bin/webhook/send
 *       timeout-ms: 10000
 *       endpoints:
 *         # 值可以是 webhook key，也可以是完整 URL
 *         default: 96e90e39-47e5-4919-9cf6-f397b9c59abe
 *         git-report: https://qyapi.weixin.qq.com/cgi-bin/webhook/send?key=xxx
 * </pre>
 *
 * <p><b>群清单的权威登记表在 `.workspace/skills/workwx_agent/workwx-registry/SKILL.md`</b>
 * （群名 → chatid / chattype / botName / webhook 地址 / 用途，含按人 @ 的手机号）。
 * 这里只是"按名字解析出 URL"的运行时兜底；新增群优先改技能，改完同步到这里。
 */
@Component
@ConfigurationProperties(prefix = "agent-platform.messaging.wecom-webhook")
public class WeComWebhookProperties {

    /** 调用方未指定 endpoint 时使用的名字。 */
    public static final String DEFAULT_ENDPOINT = "default";

    /** Webhook 发送接口地址（不含 query）。 */
    private String apiUrl = "https://qyapi.weixin.qq.com/cgi-bin/webhook/send";

    /** 单次请求超时（毫秒）。 */
    private int timeoutMs = 10000;

    /** 目标群登记表：名字 → webhook key 或完整 URL。 */
    private Map<String, String> endpoints = new LinkedHashMap<>();

    /**
     * 解析可直接 POST 的 webhook 地址。
     *
     * @param endpoint 登记表里的名字；也允许传与已配置 endpoint 同主机的完整 URL；为空取 {@link #DEFAULT_ENDPOINT}
     * @return 完整 URL；名字不存在、未配置 key 或 URL 主机不在白名单时返回 {@code null}
     */
    public String resolveUrl(String endpoint) {
        String name = (endpoint == null || endpoint.isBlank()) ? DEFAULT_ENDPOINT : endpoint.trim();
        if (isHttpUrl(name)) {
            return isAllowedUrl(name) ? name : null;
        }
        String spec = endpoints.get(name);
        if (spec == null || spec.isBlank()) {
            return null;
        }
        String trimmed = spec.trim();
        if (isHttpUrl(trimmed)) {
            return isAllowedUrl(trimmed) ? trimmed : null;
        }
        return trimTrailingSlash(apiUrl) + "?key=" + trimmed;
    }

    /** 已登记的目标群名，用于报错时提示可用取值。 */
    public Set<String> endpointNames() {
        return endpoints.keySet();
    }

    private static boolean isHttpUrl(String value) {
        return value.startsWith("http://") || value.startsWith("https://");
    }

    /**
     * 允许直接传 URL，但只允许与 api-url 或已登记 endpoint 同协议、主机、端口和接口路径，
     * 避免模型通过 endpoint 参数把 webhook 正文和 key 发到任意外部主机、其他接口或降级到 HTTP。
     */
    private boolean isAllowedUrl(String value) {
        try {
            URI uri = URI.create(value);
            if (uri.getRawUserInfo() != null || uri.getRawFragment() != null) {
                return false;
            }
            String candidateEndpoint = normalizedEndpoint(uri);
            if (candidateEndpoint == null) {
                return false;
            }
            Set<String> allowedEndpoints = new LinkedHashSet<>();
            addEndpoint(allowedEndpoints, apiUrl);
            for (String spec : endpoints.values()) {
                if (spec != null && isHttpUrl(spec.trim())) {
                    addEndpoint(allowedEndpoints, spec.trim());
                }
            }
            return allowedEndpoints.contains(candidateEndpoint);
        } catch (IllegalArgumentException e) {
            return false;
        }
    }

    private static void addEndpoint(Set<String> endpoints, String url) {
        try {
            String endpoint = normalizedEndpoint(URI.create(url));
            if (endpoint != null) {
                endpoints.add(endpoint);
            }
        } catch (IllegalArgumentException ignored) {
            // 配置本身不是合法 URL 时忽略，不扩大白名单。
        }
    }

    private static String normalizedEndpoint(URI uri) {
        String scheme = uri.getScheme();
        String host = uri.getHost();
        if (scheme == null || host == null) {
            return null;
        }
        String normalizedScheme = scheme.toLowerCase(Locale.ROOT);
        if (!"http".equals(normalizedScheme) && !"https".equals(normalizedScheme)) {
            return null;
        }
        int port = uri.getPort();
        if (port == -1) {
            port = "https".equals(normalizedScheme) ? 443 : 80;
        }
        String path = uri.getRawPath();
        if (path == null || path.isEmpty()) {
            path = "/";
        }
        return normalizedScheme + "://" + host.toLowerCase(Locale.ROOT) + ":" + port + path;
    }

    private static String trimTrailingSlash(String url) {
        String trimmed = url == null ? "" : url.trim();
        while (trimmed.endsWith("/")) {
            trimmed = trimmed.substring(0, trimmed.length() - 1);
        }
        return trimmed;
    }

    public String getApiUrl() {
        return apiUrl;
    }

    public void setApiUrl(String apiUrl) {
        this.apiUrl = apiUrl;
    }

    public int getTimeoutMs() {
        return timeoutMs;
    }

    public void setTimeoutMs(int timeoutMs) {
        this.timeoutMs = timeoutMs;
    }

    public Map<String, String> getEndpoints() {
        return endpoints;
    }

    public void setEndpoints(Map<String, String> endpoints) {
        this.endpoints = endpoints == null ? new LinkedHashMap<>() : endpoints;
    }
}

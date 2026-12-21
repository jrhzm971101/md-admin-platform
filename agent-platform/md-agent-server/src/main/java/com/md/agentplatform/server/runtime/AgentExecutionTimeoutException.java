package com.md.agentplatform.server.runtime;

import java.time.Duration;

/** Agent 执行超过平台配置的最长运行时间。 */
public class AgentExecutionTimeoutException extends RuntimeException {

    private final Duration timeout;

    public AgentExecutionTimeoutException(Duration timeout) {
        super("执行超时：超过最大允许时长 " + readable(timeout));
        this.timeout = timeout;
    }

    public Duration timeout() {
        return timeout;
    }

    private static String readable(Duration duration) {
        long seconds = Math.max(1, duration.toSeconds());
        if (seconds % 60 == 0) {
            return (seconds / 60) + " 分钟";
        }
        return seconds + " 秒";
    }
}

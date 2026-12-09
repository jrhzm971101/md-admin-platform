package com.md.agentplatform.server.config;

import lombok.Getter;
import lombok.Setter;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.stereotype.Component;

import java.time.Duration;

/**
 * 平台上下文与记忆默认参数。
 *
 * <p>Agent 的 CUSTOM 配置优先于这里；本配置只提供 DEFAULT 行为，以及 CUSTOM
 * 未填写某些可选项时的安全默认值。
 */
@Getter
@Setter
@Component
@ConfigurationProperties(prefix = "agent-platform.context")
public class ContextProperties {

    private React react = new React();
    private Memory memory = new Memory();

    @Getter
    @Setter
    public static class React {
        /** 模型声明窗口时，默认预算占窗口的百分比。 */
        private int windowRatioPercent = 80;

        /** 模型未声明窗口时使用的回退预算。 */
        private int fallbackBudgetTokens = 80_000;

        /** 单个工具结果的最大字符数。 */
        private int toolResultMaxChars = 20_000;

        /** 裁剪工具结果时保留的预览字符数。 */
        private int toolResultPreviewChars = 1_000;

        /** 常规裁剪至少保留的最近消息数。 */
        private int keepMessages = 10;

        /** 常规裁剪保护的最近工具结果数。 */
        private int recentToolResults = 3;

        /** 溢出紧急裁剪保留的消息数。 */
        private int overflowKeepMessages = 4;

        /** 溢出紧急裁剪保留的工具结果预览字符数。 */
        private int overflowToolPreviewChars = 200;
    }

    @Getter
    @Setter
    public static class Memory {
        /** HARNESS DEFAULT 的默认 Flush 间隔。 */
        private Duration defaultFlushInterval = Duration.ofMinutes(10);
    }
}

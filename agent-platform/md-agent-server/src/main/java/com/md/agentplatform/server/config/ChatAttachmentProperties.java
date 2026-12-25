package com.md.agentplatform.server.config;

import lombok.Getter;
import lombok.Setter;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.stereotype.Component;

import java.time.Duration;

/** 用户随消息上传的图片/文档在 TOS 中的持久化配置。 */
@Setter
@Getter
@Component
@ConfigurationProperties(prefix = "agent-platform.chat-attachments")
public class ChatAttachmentProperties {

    private boolean enabled = true;
    private String prefix = "md-agent-platform/chat-attachments";
    /** 历史回放每次重新签发的短时读取链接有效期。 */
    private Duration presignTtl = Duration.ofDays(7);
}

package com.md.agentplatform.server.chat;

import com.md.agentplatform.server.config.ChatAttachmentProperties;
import com.md.agentplatform.server.config.SandboxProperties;
import com.volcengine.tos.TOSV2;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/** 用户对话附件的 TOS 基础设施。关闭 Sandbox/TOS 或附件功能时不装配，普通文字对话不受影响。 */
@Configuration
@ConditionalOnProperty(
        prefix = "agent-platform.sandbox",
        name = "enabled",
        havingValue = "true",
        matchIfMissing = true)
@ConditionalOnProperty(
        prefix = "agent-platform.chat-attachments",
        name = "enabled",
        havingValue = "true",
        matchIfMissing = true)
public class ChatAttachmentInfrastructureConfig {

    @Bean
    ChatAttachmentObjectStore chatAttachmentObjectStore(
            @Qualifier("agentSandboxTosClient") TOSV2 tosClient,
            SandboxProperties sandboxProperties,
            ChatAttachmentProperties properties) {
        return new TosChatAttachmentObjectStore(
                tosClient,
                sandboxProperties.getSnapshot().getTos().getBucket());
    }
}

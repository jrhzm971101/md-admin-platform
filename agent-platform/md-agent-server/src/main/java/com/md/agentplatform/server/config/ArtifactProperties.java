package com.md.agentplatform.server.config;

import lombok.Getter;
import lombok.Setter;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.stereotype.Component;

import java.time.Duration;

/** 对话输出文件的大小、配额、保留期和对象前缀。 */
@Setter
@Getter
@Component
@ConfigurationProperties(prefix = "agent-platform.artifacts")
public class ArtifactProperties {

    private boolean enabled = true;
    private String prefix = "md-agent-platform/chat-artifacts";
    private long maxFileBytes = 20L * 1024 * 1024;
    private int maxFilesPerTurn = 10;
    private int maxFilesPerSession = 50;
    private long maxBytesPerOwner = 1024L * 1024 * 1024;
    private Duration retention = Duration.ofDays(30);
    /** TOS 预签名直链有效期；页面每次查询产物时会重新生成。 */
    private Duration presignTtl = Duration.ofDays(7);
}

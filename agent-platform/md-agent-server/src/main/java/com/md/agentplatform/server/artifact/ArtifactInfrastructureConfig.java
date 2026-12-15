package com.md.agentplatform.server.artifact;

import com.md.agentplatform.server.config.ArtifactProperties;
import com.md.agentplatform.server.config.SandboxProperties;
import com.volcengine.tos.TOSV2;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/**
 * 对话文件基础设施只在 TOS 可用时装配。
 *
 * <p>本地 profile 关闭 Sandbox 后没有 TOS 客户端，此时工具 Bean 也不存在，
 * 应用仍能正常启动；其他已显式选中的工具和普通对话不受影响。
 */
@Configuration
@ConditionalOnProperty(
        prefix = "agent-platform.sandbox",
        name = "enabled",
        havingValue = "true",
        matchIfMissing = true)
@ConditionalOnProperty(
        prefix = "agent-platform.artifacts",
        name = "enabled",
        havingValue = "true",
        matchIfMissing = true)
public class ArtifactInfrastructureConfig {

    @Bean
    ArtifactObjectStore artifactObjectStore(
            @Qualifier("agentSandboxTosClient") TOSV2 tosClient,
            SandboxProperties sandboxProperties) {
        return new TosArtifactObjectStore(
                tosClient,
                sandboxProperties.getSnapshot().getTos().getBucket());
    }

    @Bean
    ArtifactService artifactService(
            ArtifactRepository repository,
            ArtifactObjectStore objectStore,
            ArtifactProperties properties,
            SandboxProperties sandboxProperties) {
        return new ArtifactService(repository, objectStore, properties, sandboxProperties);
    }
}

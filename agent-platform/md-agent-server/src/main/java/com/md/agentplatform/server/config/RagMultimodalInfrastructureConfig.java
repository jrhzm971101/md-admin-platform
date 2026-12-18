package com.md.agentplatform.server.config;

import com.md.agentplatform.server.rag.RagResourceStorage;
import com.md.agentplatform.server.rag.TosRagResourceStorage;
import com.volcengine.tos.TOSV2;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/**
 * 只有生产/联调开启 Sandbox 的 TOS 客户端时才装配 RAG 对象存储。
 * 本地没有 TOS 时，普通纯文本文档入库仍可工作。
 */
@Configuration
@ConditionalOnProperty(
        prefix = "agent-platform.sandbox",
        name = "enabled",
        havingValue = "true",
        matchIfMissing = true)
public class RagMultimodalInfrastructureConfig {

    @Bean
    RagResourceStorage ragResourceStorage(
            @Qualifier("agentSandboxTosClient") TOSV2 tosClient,
            SandboxProperties sandboxProperties) {
        return new TosRagResourceStorage(
                tosClient,
                sandboxProperties.getSnapshot().getTos().getBucket());
    }
}

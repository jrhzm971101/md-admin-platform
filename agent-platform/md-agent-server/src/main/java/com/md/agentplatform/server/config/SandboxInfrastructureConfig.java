package com.md.agentplatform.server.config;

import com.md.agentplatform.server.sandbox.MysqlSandboxExecutionGuard;
import com.md.agentplatform.server.sandbox.TosRemoteSnapshotClient;
import com.volcengine.tos.TOSV2;
import com.volcengine.tos.TOSV2ClientBuilder;
import io.agentscope.harness.agent.sandbox.snapshot.RemoteSnapshotSpec;
import io.agentscope.harness.agent.sandbox.snapshot.SandboxSnapshotSpec;
import io.fabric8.kubernetes.client.Config;
import io.fabric8.kubernetes.client.KubernetesClient;
import io.fabric8.kubernetes.client.KubernetesClientBuilder;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

import javax.sql.DataSource;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;

/**
 * Harness sandbox 基础设施：Kubernetes、TOS 快照、MySQL 租约锁。
 */
@Configuration
@ConditionalOnProperty(
        prefix = "agent-platform.sandbox",
        name = "enabled",
        havingValue = "true",
        matchIfMissing = true
)
public class SandboxInfrastructureConfig {

    private static final Logger log = LoggerFactory.getLogger(SandboxInfrastructureConfig.class);

    @Bean(destroyMethod = "close")
    public KubernetesClient agentSandboxKubernetesClient(SandboxProperties properties)
            throws IOException {
        KubernetesClientBuilder builder = new KubernetesClientBuilder();
        String kubeconfigPath = properties.getKubeconfigPath();
        if (kubeconfigPath != null && !kubeconfigPath.isBlank()) {
            String kubeconfig = Files.readString(Path.of(kubeconfigPath.trim()));
            builder.withConfig(Config.fromKubeconfig(kubeconfig));
        }
        return builder.build();
    }

    @Bean("agentSandboxTosClient")
    public TOSV2 agentSandboxTosClient(SandboxProperties properties) {
        SandboxProperties.Tos tos = properties.getSnapshot().getTos();
        require(tos.getRegion(), "agent-platform.sandbox.snapshot.tos.region");
        require(tos.getEndpoint(), "agent-platform.sandbox.snapshot.tos.endpoint");
        require(tos.getBucket(), "agent-platform.sandbox.snapshot.tos.bucket");
        require(tos.getAccessKey(), "agent-platform.sandbox.snapshot.tos.access-key");
        require(tos.getSecretKey(), "agent-platform.sandbox.snapshot.tos.secret-key");
        log.info("[sandbox] TOS snapshot store: bucket={} prefix={}",
                tos.getBucket(), tos.getPrefix());
        return new TOSV2ClientBuilder().build(
                tos.getRegion(), tos.getEndpoint(), tos.getAccessKey(), tos.getSecretKey());
    }

    @Bean("agentSandboxSnapshotSpec")
    public SandboxSnapshotSpec agentSandboxSnapshotSpec(
            SandboxProperties properties,
            @Qualifier("agentSandboxTosClient") TOSV2 tosClient) {
        SandboxProperties.Tos tos = properties.getSnapshot().getTos();
        return new RemoteSnapshotSpec(new TosRemoteSnapshotClient(
                tosClient,
                tos.getBucket(),
                tos.getPrefix(),
                properties.getSnapshot().getExcludePaths()));
    }

    @Bean("agentSandboxExecutionGuard")
    public MysqlSandboxExecutionGuard agentSandboxExecutionGuard(
            DataSource dataSource, SandboxProperties properties) {
        log.info("[sandbox] MySQL execution lock: table={} lease={} retry={}",
                properties.getMysqlLock().getTableName(),
                properties.getMysqlLock().getLeaseDuration(),
                properties.getMysqlLock().getRetryInterval());
        return new MysqlSandboxExecutionGuard(dataSource, properties.getMysqlLock());
    }

    private static void require(String value, String key) {
        if (value == null || value.isBlank()) {
            throw new IllegalStateException("Missing required sandbox config: " + key);
        }
    }
}

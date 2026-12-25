package com.md.agentplatform.server.config;

import com.md.agentplatform.server.sandbox.MysqlSandboxExecutionGuard;
import com.md.agentplatform.server.sandbox.SandboxIdleCleanupJob;
import com.md.agentplatform.server.sandbox.SessionReusableKubernetesSandboxClient;
import com.md.agentplatform.server.sandbox.SnapshotFilterPolicy;
import com.md.agentplatform.server.sandbox.TosRemoteSnapshotClient;
import com.volcengine.tos.TOSV2;
import com.volcengine.tos.TOSV2ClientBuilder;
import io.agentscope.extensions.sandbox.kubernetes.KubernetesSandboxClientOptions;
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
            SnapshotFilterPolicy snapshotFilterPolicy,
            @Qualifier("agentSandboxTosClient") TOSV2 tosClient) {
        SandboxProperties.Tos tos = properties.getSnapshot().getTos();
        return new RemoteSnapshotSpec(new TosRemoteSnapshotClient(
                tosClient,
                tos.getBucket(),
                tos.getPrefix(),
                snapshotFilterPolicy));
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

    /**
     * SESSION 复用版的 Kubernetes SandboxClient。
     *
     * <p>默认选项在这里统一注入：router 地址、kube client 以及兜底最大生命周期。
     * {@link SessionReusableKubernetesSandboxClient} 会把 release 时的 terminate 改为
     * closeConnection，让同一 session 的下一轮直接恢复存活 claim。
     */
    @Bean("agentSandboxClient")
    public SessionReusableKubernetesSandboxClient agentSandboxClient(
            SandboxProperties properties,
            @Qualifier("agentSandboxKubernetesClient") KubernetesClient kubernetesClient) {
        KubernetesSandboxClientOptions options = new KubernetesSandboxClientOptions();
        options.setKubernetesClient(kubernetesClient);
        options.setNamespace(properties.getNamespace());
        options.setWarmPoolName(properties.getWarmPoolName());
        options.setWorkspaceRoot(properties.getWorkspaceRoot());
        options.setFileApiBaseDir(properties.getFileApiBaseDir());
        options.setServerPort(properties.getServerPort());
        if (properties.getRouterUrl() != null && !properties.getRouterUrl().isBlank()) {
            options.setApiUrl(properties.getRouterUrl().trim());
        }
        if (properties.getMaxLifetime() != null
                && properties.getMaxLifetime().toSeconds() > 0) {
            options.setShutdownAfterSeconds(properties.getMaxLifetime().toSeconds());
        }
        log.info("[sandbox] SESSION reuse={}, idleTimeout={}, maxLifetime={}",
                properties.isSessionReuse(),
                properties.getIdleTimeout(),
                properties.getMaxLifetime());
        return new SessionReusableKubernetesSandboxClient(
                options, kubernetesClient, properties);
    }

    /** 清理空闲 SESSION 沙箱；沙箱复用时必须由平台负责回收，否则 claim 会长期占用资源。 */
    @Bean
    public SandboxIdleCleanupJob sandboxIdleCleanupJob(
            @Qualifier("agentSandboxKubernetesClient") KubernetesClient kubernetesClient,
            SandboxProperties properties,
            @Qualifier("agentSandboxSnapshotSpec") SandboxSnapshotSpec snapshotSpec) {
        return new SandboxIdleCleanupJob(kubernetesClient, properties, snapshotSpec);
    }

    private static void require(String value, String key) {
        if (value == null || value.isBlank()) {
            throw new IllegalStateException("Missing required sandbox config: " + key);
        }
    }
}

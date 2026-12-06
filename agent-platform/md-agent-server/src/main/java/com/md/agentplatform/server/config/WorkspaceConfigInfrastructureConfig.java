package com.md.agentplatform.server.config;

import com.md.agentplatform.server.workspace.TosWorkspaceObjectStore;
import com.md.agentplatform.server.workspace.WorkspaceObjectStore;
import com.volcengine.tos.TOSV2;
import com.volcengine.tos.TOSV2ClientBuilder;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/**
 * 工作区配置对象存储。
 *
 * <p>只依赖 TOS，不依赖 Kubernetes Sandbox。这样没有 kubeconfig 的本地环境也能启动页面
 * 配置 CRUD；Agent 执行时如果 Sandbox 开启，仍由同步中间件按 revision 投影到运行沙盒。
 */
@Configuration
@ConditionalOnProperty(
        prefix = "agent-platform.workspace-config",
        name = "enabled",
        havingValue = "true",
        matchIfMissing = true
)
public class WorkspaceConfigInfrastructureConfig {

    private static final Logger log =
            LoggerFactory.getLogger(WorkspaceConfigInfrastructureConfig.class);

    @Bean("workspaceConfigTosClient")
    public TOSV2 workspaceConfigTosClient(SandboxProperties properties) {
        SandboxProperties.Tos tos = properties.getSnapshot().getTos();
        require(tos.getRegion(), "agent-platform.sandbox.snapshot.tos.region");
        require(tos.getEndpoint(), "agent-platform.sandbox.snapshot.tos.endpoint");
        require(tos.getBucket(), "agent-platform.sandbox.snapshot.tos.bucket");
        require(tos.getAccessKey(), "agent-platform.sandbox.snapshot.tos.access-key");
        require(tos.getSecretKey(), "agent-platform.sandbox.snapshot.tos.secret-key");
        log.info("[workspace-config] TOS store: bucket={} prefix={}",
                tos.getBucket(), tos.getWorkspaceConfigPrefix());
        return new TOSV2ClientBuilder().build(
                tos.getRegion(), tos.getEndpoint(), tos.getAccessKey(), tos.getSecretKey());
    }

    @Bean("workspaceConfigObjectStore")
    public WorkspaceObjectStore workspaceConfigObjectStore(
            SandboxProperties properties, TOSV2 workspaceConfigTosClient) {
        return new TosWorkspaceObjectStore(
                workspaceConfigTosClient,
                properties.getSnapshot().getTos().getBucket());
    }

    private static void require(String value, String key) {
        if (value == null || value.isBlank()) {
            throw new IllegalStateException("Missing required workspace config: " + key);
        }
    }
}

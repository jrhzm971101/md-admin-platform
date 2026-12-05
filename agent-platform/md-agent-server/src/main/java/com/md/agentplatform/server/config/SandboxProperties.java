package com.md.agentplatform.server.config;

import io.agentscope.harness.agent.IsolationScope;
import lombok.Getter;
import lombok.Setter;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.stereotype.Component;

import java.time.Duration;
import java.util.List;

/**
 * Harness 默认沙箱配置。
 */
@Setter
@Getter
@Component
@ConfigurationProperties(prefix = "agent-platform.sandbox")
public class SandboxProperties {

    private boolean enabled = true;
    private String namespace = "md-agent-sandbox";
    private String warmPoolName = "md-agent-pool";
    private String workspaceRoot = "/workspace";
    private String fileApiBaseDir = "/workspace";
    private int serverPort = 8888;
    private String routerUrl =
            "http://sandbox-router-svc.md-agent-sandbox.svc.cluster.local:8080";
    private String kubeconfigPath;
    private IsolationScope isolationScope = IsolationScope.SESSION;
    private List<String> workspaceProjectionRoots = List.of(
            "AGENTS.md", "skills", "subagents", "knowledge", ".skills-cache");

    private Snapshot snapshot = new Snapshot();
    private MysqlLock mysqlLock = new MysqlLock();

    @Setter
    @Getter
    public static class Snapshot {
        private Tos tos = new Tos();
    }

    @Setter
    @Getter
    public static class Tos {
        private String region = "cn-beijing";
        private String endpoint = "tos-cn-beijing.volces.com";
        private String bucket;
        private String accessKey;
        private String secretKey;
        private String prefix = "md-agent-platform/sandbox-snapshots";
    }

    @Setter
    @Getter
    public static class MysqlLock {
        private String tableName = "agent_sandbox_execution_lock";
        private Duration leaseDuration = Duration.ofMinutes(3);
        private Duration retryInterval = Duration.ofMillis(200);
    }
}

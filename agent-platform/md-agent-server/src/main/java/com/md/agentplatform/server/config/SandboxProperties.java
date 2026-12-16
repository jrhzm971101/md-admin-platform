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
    /**
     * 是否让同一隔离槽（当前为 SESSION）的沙箱跨轮存活。
     *
     * <p>开启后，一次调用结束只关闭与沙箱的连接并刷新工作区快照，不删除 SandboxClaim；
     * 下一轮直接 resume 同一个存活沙箱。空闲清理任务会在超过 {@link #idleTimeout}
     * 没有使用时删除 claim，避免资源泄漏。
     */
    private boolean sessionReuse = true;
    /** SESSION 沙箱的空闲存活时间；超过该时间没有任何使用会被清理任务删除。 */
    private Duration idleTimeout = Duration.ofMinutes(30);
    /** 空闲清理任务的轮询间隔（毫秒）。 */
    private long idleCleanupIntervalMs = 60_000L;
    /**
     * 单个 SandboxClaim 的兜底最大生命周期；即使清理任务异常，Kubernetes controller
     * 也会在到期后自动删除，避免永久占用节点资源。
     */
    private Duration maxLifetime = Duration.ofHours(24);
    /**
     * 新 Sandbox 的初始投影。TOS 配置仓库会在 Agent 调用前按 revision 覆盖这些文件；
     * 保留宿主模板是从旧部署平滑迁移的兜底，TOS 中显式删除/tombstone 后仍会生效。
     */
    private List<String> workspaceProjectionRoots = List.of(
            "AGENTS.md", "subagents", "knowledge", ".skills-cache");

    private Snapshot snapshot = new Snapshot();
    private MysqlLock mysqlLock = new MysqlLock();

    @Setter
    @Getter
    public static class Snapshot {
        private Tos tos = new Tos();

        /**
         * 会话快照排除路径；按工作区相对路径匹配。
         *
         * <p>受管配置（AGENTS.md、tools.json、subagents、knowledge、
         * .workspace-config-revision）始终排除，不依赖本列表。
         * 目录规则以 {@code /} 结尾；也支持 Java glob，例如 {@code code/**}。
         */
        private List<String> excludePaths = List.of(
                "code/",
                "node_modules/",
                "target/",
                "dist/",
                "build/",
                ".gradle/",
                ".cache/");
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
        /** 可维护工作区配置对象前缀；与运行态会话快照分开。 */
        private String workspaceConfigPrefix = "md-agent-platform/workspace-config";
    }

    @Setter
    @Getter
    public static class MysqlLock {
        private String tableName = "agent_sandbox_execution_lock";
        private Duration leaseDuration = Duration.ofMinutes(3);
        private Duration retryInterval = Duration.ofMillis(200);
    }
}

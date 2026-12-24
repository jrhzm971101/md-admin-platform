package com.md.agentplatform.server.config;

import lombok.Getter;
import lombok.Setter;
import jakarta.annotation.PostConstruct;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.stereotype.Component;

import java.time.Duration;
import java.util.List;

/**
 * 可运维的运行参数。
 *
 * <p>这里只放会随环境、部署规格或业务规模调整的默认值与阈值。协议字段、
 * 状态枚举和不可放宽的安全边界仍保留在代码中。
 */
@Getter
@Setter
@Component
@ConfigurationProperties(prefix = "agent-platform.runtime")
public class PlatformRuntimeProperties {

    private Workspace workspace = new Workspace();
    private State state = new State();
    private Environment environment = new Environment();
    private Mcp mcp = new Mcp();
    private Model model = new Model();
    private Overview overview = new Overview();
    private Async async = new Async();
    private Agent agent = new Agent();
    private Trace trace = new Trace();
    private Chat chat = new Chat();
    private Schedule schedule = new Schedule();
    private Tools tools = new Tools();
    private Messaging messaging = new Messaging();

    @PostConstruct
    void validate() {
        positive("workspace.admin-read-chars", workspace.getAdminReadChars());
        positive("workspace.admin-write-chars", workspace.getAdminWriteChars());
        positive("workspace.runtime-read-bytes", workspace.getRuntimeReadBytes());
        positive("workspace.config-read-bytes", workspace.getConfigReadBytes());
        positive("workspace.config-diff-lines", workspace.getConfigDiffLines());
        positive("workspace.config-path-chars", workspace.getConfigPathChars());
        positive("state.raw-read-bytes", state.getRawReadBytes());
        positive("state.max-messages", state.getMaxMessages());
        positive("state.default-page-size", state.getDefaultPageSize());
        positive("state.max-page-size", state.getMaxPageSize());
        positive("environment.max-value-chars", environment.getMaxValueChars());
        duration("mcp.database-default-timeout", mcp.getDatabaseDefaultTimeout());
        duration("mcp.stateless-default-timeout", mcp.getStatelessDefaultTimeout());
        positive("model.usage-window-days", model.getUsageWindowDays());
        duration("model.probe-timeout", model.getProbeTimeout());
        duration("model.connect-timeout", model.getConnectTimeout());
        positive("overview.recent-runs", overview.getRecentRuns());
        positive("overview.recent-changes", overview.getRecentChanges());
        positive("overview.attention-limit", overview.getAttentionLimit());
        positive("overview.failure-agents", overview.getFailureAgents());
        positive("overview.idle-window-days", overview.getIdleWindowDays());
        positive("async.core-pool-size", async.getCorePoolSize());
        positive("async.max-pool-size", async.getMaxPoolSize());
        positive("async.queue-capacity", async.getQueueCapacity());
        if (async.getCorePoolSize() > async.getMaxPoolSize()) {
            throw new IllegalArgumentException(
                    "agent-platform.runtime.async.core-pool-size 不能大于 max-pool-size");
        }
        duration("agent.assembly-timeout", agent.getAssemblyTimeout());
        // 0 是显式关闭开关，表示不设置顶层 run 的总时长上限；负数仍然非法。
        nonNegativeDuration("agent.max-execution-time", agent.getMaxExecutionTime());
        positive("trace.text-chars", trace.getTextChars());
        positive("trace.args-chars", trace.getArgsChars());
        positive("trace.label-chars", trace.getLabelChars());
        String toolDetailMode = trace.getToolDetailMode();
        if (toolDetailMode == null || !("FULL".equalsIgnoreCase(toolDetailMode.trim())
                || "SUMMARY".equalsIgnoreCase(toolDetailMode.trim()))) {
            throw new IllegalArgumentException(
                    "agent-platform.runtime.trace.tool-detail-mode 只能是 FULL 或 SUMMARY: "
                            + toolDetailMode);
        }
        duration("trace.async-poll-timeout", trace.getAsyncPollTimeout());
        duration("trace.shutdown-flush-timeout", trace.getShutdownFlushTimeout());
        positive("trace.stream-wakeup-buffer", trace.getStreamWakeupBuffer());
        positive("trace.recent-runs", trace.getRecentRuns());
        positive("trace.recent-workflow-runs", trace.getRecentWorkflowRuns());
        duration("chat.pending-confirmation-ttl", chat.getPendingConfirmationTtl());
        positive("schedule.default-timeout-ms", schedule.getDefaultTimeoutMs());
        positive("schedule.min-interval-ms", schedule.getMinIntervalMs());
        positive("schedule.max-per-actor", schedule.getMaxPerActor());
        positive("schedule.max-per-agent", schedule.getMaxPerAgent());
        positive("schedule.output-preview-chars", schedule.getOutputPreviewChars());
        validateTools();
        validateMessaging();
    }

    private void validateTools() {
        Tools t = tools;
        positive("tools.mysql.default-rows", t.getMysql().getDefaultRows());
        positive("tools.mysql.hard-max-rows", t.getMysql().getHardMaxRows());
        positive("tools.mysql.default-timeout-seconds", t.getMysql().getDefaultTimeoutSeconds());
        positive("tools.mysql.hard-timeout-seconds", t.getMysql().getHardTimeoutSeconds());
        notGreater("tools.mysql.default-rows", t.getMysql().getDefaultRows(),
                "tools.mysql.hard-max-rows", t.getMysql().getHardMaxRows());
        notGreater("tools.mysql.default-timeout-seconds", t.getMysql().getDefaultTimeoutSeconds(),
                "tools.mysql.hard-timeout-seconds", t.getMysql().getHardTimeoutSeconds());
        positive("tools.git.log-default-count", t.getGit().getLogDefaultCount());
        positive("tools.git.log-hard-count", t.getGit().getLogHardCount());
        positive("tools.git.log-max-pages", t.getGit().getLogMaxPages());
        positive("tools.git.show-commit-default-files", t.getGit().getShowCommitDefaultFiles());
        positive("tools.git.show-commit-hard-files", t.getGit().getShowCommitHardFiles());
        positive("tools.git.show-diff-default-chars", t.getGit().getShowDiffDefaultChars());
        positive("tools.git.show-diff-hard-chars", t.getGit().getShowDiffHardChars());
        notGreater("tools.git.log-default-count", t.getGit().getLogDefaultCount(),
                "tools.git.log-hard-count", t.getGit().getLogHardCount());
        notGreater("tools.git.show-commit-default-files", t.getGit().getShowCommitDefaultFiles(),
                "tools.git.show-commit-hard-files", t.getGit().getShowCommitHardFiles());
        notGreater("tools.git.show-diff-default-chars", t.getGit().getShowDiffDefaultChars(),
                "tools.git.show-diff-hard-chars", t.getGit().getShowDiffHardChars());
        positive("tools.gitlab.page-size", t.getGitlab().getPageSize());
        positive("tools.gitlab.max-pages", t.getGitlab().getMaxPages());
        positive("tools.gitlab.diff-default-files", t.getGitlab().getDiffDefaultFiles());
        positive("tools.gitlab.diff-hard-files", t.getGitlab().getDiffHardFiles());
        notGreater("tools.gitlab.commits-default-count",
                t.getGitlab().getCommitsDefaultCount(),
                "tools.gitlab.commits-hard-count", t.getGitlab().getCommitsHardCount());
        notGreater("tools.gitlab.events-default-count",
                t.getGitlab().getEventsDefaultCount(),
                "tools.gitlab.events-hard-count", t.getGitlab().getEventsHardCount());
        notGreater("tools.gitlab.merge-requests-default-count",
                t.getGitlab().getMergeRequestsDefaultCount(),
                "tools.gitlab.merge-requests-hard-count",
                t.getGitlab().getMergeRequestsHardCount());
        notGreater("tools.gitlab.pipelines-default-count",
                t.getGitlab().getPipelinesDefaultCount(),
                "tools.gitlab.pipelines-hard-count",
                t.getGitlab().getPipelinesHardCount());
        notGreater("tools.gitlab.diff-default-files", t.getGitlab().getDiffDefaultFiles(),
                "tools.gitlab.diff-hard-files", t.getGitlab().getDiffHardFiles());
        notGreater("tools.gitlab.diff-default-chars", t.getGitlab().getDiffDefaultChars(),
                "tools.gitlab.diff-hard-chars", t.getGitlab().getDiffHardChars());
        positive("tools.image-registry.page-size", t.getImageRegistry().getPageSize());
        positive("tools.image-registry.max-pages", t.getImageRegistry().getMaxPages());
        positive("tools.image-registry.timeout-ms", t.getImageRegistry().getTimeoutMs());
        positive("tools.image-registry.max-error-body-chars",
                t.getImageRegistry().getMaxErrorBodyChars());
        positive("tools.skywalking.timeline-spans", t.getSkywalking().getTimelineSpans());
        positive("tools.grafana.query-series", t.getGrafana().getQuerySeries());
        positive("tools.grafana.query-points", t.getGrafana().getQueryPoints());
        positive("tools.nacos.default-timeout-ms", t.getNacos().getDefaultTimeoutMs());
        positive("tools.nacos.config-list-page-size", t.getNacos().getConfigListPageSize());
        positive("tools.workday.timeout-ms", t.getWorkday().getTimeoutMs());
    }

    private void validateMessaging() {
        WeComBot bot = messaging.getWecomBot();
        if (bot.getWsUrl() == null || bot.getWsUrl().isBlank()) {
            throw new IllegalArgumentException("agent-platform.runtime.messaging.wecom-bot.ws-url 不能为空");
        }
        duration("messaging.wecom-bot.health-snapshot-delay", bot.getHealthSnapshotDelay());
        duration("messaging.wecom-bot.connect-timeout", bot.getConnectTimeout());
        duration("messaging.wecom-bot.response-timeout", bot.getResponseTimeout());
        duration("messaging.wecom-bot.partial-response-timeout", bot.getPartialResponseTimeout());
        duration("messaging.wecom-bot.heartbeat", bot.getHeartbeat());
        duration("messaging.wecom-bot.pong-timeout", bot.getPongTimeout());
        duration("messaging.wecom-bot.reconnect-min", bot.getReconnectMin());
        duration("messaging.wecom-bot.reconnect-max", bot.getReconnectMax());
        duration("messaging.wecom-bot.retry-delay", bot.getRetryDelay());
        duration("messaging.wecom-bot.close-delay", bot.getCloseDelay());
        duration("messaging.wecom-bot.reply-retry-delay", bot.getReplyRetryDelay());
        duration("messaging.wecom-bot.send-retry-max-wait", bot.getSendRetryMaxWait());
        duration("messaging.wecom-bot.stream-finish-retry-max-wait",
                bot.getStreamFinishRetryMaxWait());
        positive("messaging.wecom-bot.final-content-log-chars",
                bot.getFinalContentLogChars());
        positive("messaging.wecom-bot.max-retries", bot.getMaxRetries());
        positive("messaging.wecom-bot.log-content-chars", bot.getLogContentChars());
        positive("messaging.wecom-bot.think-content-chars", bot.getThinkContentChars());
        positive("messaging.wecom-bot.final-think-chars", bot.getFinalThinkChars());
    }

    private static void positive(String key, long value) {
        if (value <= 0) {
            throw new IllegalArgumentException(
                    "agent-platform.runtime." + key + " 必须大于 0");
        }
    }

    private static void duration(String key, Duration value) {
        if (value == null || value.isZero() || value.isNegative()) {
            throw new IllegalArgumentException(
                    "agent-platform.runtime." + key + " 必须是正时长");
        }
    }

    private static void nonNegativeDuration(String key, Duration value) {
        if (value == null || value.isNegative()) {
            throw new IllegalArgumentException(
                    "agent-platform.runtime." + key + " 必须是非负时长（0 表示关闭）");
        }
    }

    private static void notGreater(String key, long value, String hardKey, long hardValue) {
        if (value > hardValue) {
            throw new IllegalArgumentException(
                    "agent-platform.runtime." + key + " 不能大于 " + hardKey);
        }
    }

    @Getter
    @Setter
    public static class Workspace {
        /** 工作区管理页单次读取字符数。 */
        private int adminReadChars = 512 * 1024;
        /** 工作区管理页单次写入字符数。 */
        private int adminWriteChars = 1024 * 1024;
        /** Sandbox 运行态文件读取字节数。 */
        private int runtimeReadBytes = 512 * 1024;
        /** TOS 可维护配置文件最大字节数。 */
        private int configReadBytes = 2 * 1024 * 1024;
        /** 在线 diff 的最大行数。 */
        private int configDiffLines = 4_000;
        /** 配置文件逻辑路径最大字符数。 */
        private int configPathChars = 384;
        /** 配置版本列表默认条数。 */
        private int versionDefaultLimit = 50;
        /** 配置版本列表最大条数。 */
        private int versionMaxLimit = 200;
        /**
         * 运行态工作区页面允许只读浏览的路径，使用工作区相对路径。
         *
         * <p>目录以 {@code /} 结尾（如 {@code code/}），文件写完整路径（如
         * {@code MEMORY.md}）。该配置位于 Nacos，可在不发版的情况下调整页面可见范围。
         * 它只控制浏览权限；是否写入 TOS 会话快照由
         * {@code agent-platform.sandbox.snapshot.exclude-paths} 控制。
         */
        private List<String> runtimeVisiblePaths = List.of("code/", "memory/", "MEMORY.md");
    }

    @Getter
    @Setter
    public static class State {
        private long rawReadBytes = 4L * 1024 * 1024;
        private int maxMessages = 500;
        private int messageFieldChars = 20_000;
        private int previewMessages = 20;
        private int previewChars = 400;
        private int summaryChars = 2_000;
        private int taskChars = 200;
        private int pathChars = 512;
        private int shortChars = 64;
        private int tasksLimit = 200;
        private int toolGroupsLimit = 50;
        private int defaultPageSize = 20;
        private int maxPageSize = 200;
    }

    @Getter
    @Setter
    public static class Environment {
        private int maxValueChars = 4_096;
    }

    @Getter
    @Setter
    public static class Mcp {
        private Duration databaseDefaultTimeout = Duration.ofSeconds(120);
        private Duration statelessDefaultTimeout = Duration.ofSeconds(60);
    }

    @Getter
    @Setter
    public static class Model {
        private int usageWindowDays = 7;
        private Duration probeTimeout = Duration.ofSeconds(8);
        private Duration connectTimeout = Duration.ofSeconds(5);
    }

    @Getter
    @Setter
    public static class Overview {
        private int recentRuns = 8;
        private int recentChanges = 8;
        private int attentionLimit = 6;
        private int failureAgents = 3;
        private int idleWindowDays = 7;
    }

    @Getter
    @Setter
    public static class Async {
        private int corePoolSize = 4;
        private int maxPoolSize = 32;
        private int queueCapacity = 1_000;
    }

    @Getter
    @Setter
    public static class Agent {
        private Duration assemblyTimeout = Duration.ofMinutes(5);
        /**
         * 单次顶层 Agent 执行的最长时长；超时后取消整条流，避免页面无限等待。
         * 设为 0 表示显式关闭总时长限制。
         */
        private Duration maxExecutionTime = Duration.ofHours(1);
    }

    @Getter
    @Setter
    public static class Trace {
        private int textChars = 300;
        private int argsChars = 500;
        private int labelChars = 60;
        /**
         * 轨迹里的普通工具调用落库粒度：
         * FULL 每个工具单独一对事件；SUMMARY 只单独保留关键工具，其余在 run 收口时折叠成统计节点。
         *
         * <p>默认 SUMMARY，避免长任务把普通工具逐条写爆；需要排障时显式切 FULL。
         */
        private String toolDetailMode = "SUMMARY";
        private Duration asyncPollTimeout = Duration.ofMillis(200);
        private Duration shutdownFlushTimeout = Duration.ofSeconds(10);
        private int streamWakeupBuffer = 256;
        private int recentRuns = 500;
        private int recentWorkflowRuns = 200;
    }

    @Getter
    @Setter
    public static class Chat {
        private Duration pendingConfirmationTtl = Duration.ofMinutes(10);
    }

    @Getter
    @Setter
    public static class Schedule {
        private long defaultTimeoutMs = 30 * 60 * 1000L;
        private long minIntervalMs = 60_000L;
        private int defaultPageSize = 100;
        private int maxPerActor = 100;
        private int maxPerAgent = 20;
        private int outputPreviewChars = 4_000;
    }

    @Getter
    @Setter
    public static class Tools {
        private MySql mysql = new MySql();
        private Git git = new Git();
        private GitLab gitlab = new GitLab();
        private ImageRegistry imageRegistry = new ImageRegistry();
        private Rancher rancher = new Rancher();
        private SkyWalking skywalking = new SkyWalking();
        private Grafana grafana = new Grafana();
        private Nacos nacos = new Nacos();
        private Workday workday = new Workday();
    }

    @Getter
    @Setter
    public static class MySql {
        private int defaultRows = 200;
        private int hardMaxRows = 5_000;
        private int metadataDefaultRows = 1_000;
        private int defaultTimeoutSeconds = 30;
        private int hardTimeoutSeconds = 300;
        private int connectTimeoutSeconds = 10;
        private int socketTimeoutPaddingSeconds = 5;
    }

    @Getter
    @Setter
    public static class Git {
        private int logDefaultCount = 50;
        private int logHardCount = 1_000;
        private int logMaxPages = 50;
        private int logMessageChars = 4_000;
        private int showCommitDefaultFiles = 200;
        private int showCommitHardFiles = 2_000;
        private int showDiffDefaultContext = 3;
        private int showDiffDefaultChars = 200_000;
        private int showDiffHardChars = 2_000_000;
    }

    @Getter
    @Setter
    public static class GitLab {
        private int pageSize = 100;
        private int maxPages = 20;
        private int commitsDefaultCount = 100;
        private int commitsHardCount = 1_000;
        private int eventsDefaultCount = 100;
        private int eventsHardCount = 1_000;
        private int mergeRequestsDefaultCount = 100;
        private int mergeRequestsHardCount = 1_000;
        private int pipelinesDefaultCount = 20;
        private int pipelinesHardCount = 200;
        private int diffDefaultFiles = 20;
        private int diffHardFiles = 200;
        private int diffDefaultChars = 4_000;
        private int diffHardChars = 20_000;
        private long tokenCacheSeconds = 3_600;
        private long tokenExpirySkewSeconds = 60;
    }

    /** CMR 镜像查询与 Kubernetes 镜像更新共用的参数。 */
    @Getter
    @Setter
    public static class ImageRegistry {
        private int pageSize = 100;
        /** 更新前按 tag 查制品时最多扫描的页数，避免无界翻页。 */
        private int maxPages = 20;
        private int timeoutMs = 15_000;
        private int maxErrorBodyChars = 500;
    }

    /** Rancher Kubernetes 代理的 HTTP 请求参数。 */
    @Getter
    @Setter
    public static class Rancher {
        private int timeoutMs = 15_000;
        private int maxErrorBodyChars = 500;
    }

    @Getter
    @Setter
    public static class SkyWalking {
        private int timelineSpans = 500;
        private int slowSpans = 15;
        private int externalCalls = 50;
        private int sqls = 50;
        private int errors = 10;
        private int sqlChars = 600;
        private int stackChars = 1_200;
    }

    @Getter
    @Setter
    public static class Grafana {
        private int queryExpressions = 5;
        private int querySeries = 10;
        private int queryPoints = 60;
        private int discoveryItems = 200;
        private int dashboardPanels = 120;
        private int dashboardExpressionChars = 600;
        private int alerts = 30;
        private int alertRules = 30;
        private int alertLabelChars = 400;
        private int alertTextChars = 300;
        private int alertExpressionChars = 300;
    }

    @Getter
    @Setter
    public static class Nacos {
        private long defaultTimeoutMs = 5_000;
        private long defaultPublishTimeoutMs = 15_000;
        private long tokenTtlSeconds = 3_600;
        private int configListPageSize = 500;
        private int configListMaxItems = 2_000;
    }

    @Getter
    @Setter
    public static class Workday {
        private String holidayApiUrl = "https://timor.tech/api/holiday/year/%d";
        private int timeoutMs = 5_000;
        private String userAgent = "Mozilla/5.0";
    }

    @Getter
    @Setter
    public static class Messaging {
        private WeComBot wecomBot = new WeComBot();
    }

    @Getter
    @Setter
    public static class WeComBot {
        private String wsUrl = "wss://openws.work.weixin.qq.com";
        private Duration healthSnapshotDelay = Duration.ofSeconds(5);
        private Duration connectTimeout = Duration.ofSeconds(30);
        private Duration responseTimeout = Duration.ofSeconds(10);
        private Duration partialResponseTimeout = Duration.ofSeconds(5);
        private int maxRetries = 3;
        private int logContentChars = 200;
        private int thinkContentChars = 1_000;
        private int finalThinkChars = 500;
        private Duration imageDownloadTimeout = Duration.ofSeconds(30);
        private Duration retryDelay = Duration.ofMillis(500);
        private Duration closeDelay = Duration.ofMillis(200);
        private Duration replyRetryDelay = Duration.ofMillis(500);
        private Duration sendRetryMaxWait = Duration.ofSeconds(10);
        private Duration streamFinishRetryMaxWait = Duration.ofSeconds(60);
        private int finalContentLogChars = 500;
        private Duration heartbeat = Duration.ofSeconds(30);
        private Duration pongTimeout = Duration.ofSeconds(90);
        private Duration reconnectMin = Duration.ofSeconds(2);
        private Duration reconnectMax = Duration.ofSeconds(30);
    }
}

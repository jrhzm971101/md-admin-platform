package com.md.agentplatform.server.agent;

import com.md.agentplatform.model.agent.model.AgentDefinition;

import com.md.agentplatform.model.agent.model.ToolDefinitionKind;
import com.md.agentplatform.model.agent.model.ToolMeta;

import com.md.agentplatform.server.agent.middleware.AgentTraceRuntime;
import com.md.agentplatform.server.agent.middleware.AgentLifecycleTraceMiddleware;
import com.md.agentplatform.server.agent.middleware.AgentReasoningTraceMiddleware;
import com.md.agentplatform.server.agent.middleware.AgentActingTraceMiddleware;
import com.md.agentplatform.server.agent.middleware.AgentControlEventTraceMiddleware;
import com.md.agentplatform.server.agent.middleware.BusinessErrorGuardMiddleware;
import com.md.agentplatform.server.agent.middleware.ReactContextGuardMiddleware;
import com.md.agentplatform.server.config.AgentPlatformProperties;
import com.md.agentplatform.server.config.ContextProperties;
import com.md.agentplatform.server.config.PlatformRuntimeProperties;
import com.md.agentplatform.server.config.SandboxProperties;
import com.md.agentplatform.server.model.DbModelFactory;
import com.md.agentplatform.server.permission.CompiledAgentPermission;
import com.md.agentplatform.server.permission.RuleContextCompiler;
import com.md.agentplatform.server.sandbox.MysqlSandboxExecutionGuard;
import com.md.agentplatform.server.sandbox.SessionReusableKubernetesSandboxClient;
import com.md.agentplatform.server.workspace.WorkspaceConfigService;
import com.md.agentplatform.server.chat.ChatAttachmentSandboxService;
import com.md.agentplatform.server.workspace.WorkspaceConfigSyncMiddleware;
import com.md.agentplatform.model.trace.model.AgentTraceRun;
import com.md.agentplatform.model.toolgroup.model.ToolGroupSpec;
import io.agentscope.core.ReActAgent;
import io.agentscope.core.agent.Agent;
import io.agentscope.core.middleware.MiddlewareBase;
import io.agentscope.core.tracing.OtelTracingMiddleware;
import io.agentscope.core.skill.AgentSkill;
import io.agentscope.core.skill.DynamicSkillMiddleware;
import io.agentscope.core.skill.repository.AgentSkillRepository;
import io.agentscope.core.state.AgentStateStore;
import io.agentscope.core.state.ConflictPolicy;
import io.agentscope.core.tool.Toolkit;
import io.agentscope.core.tool.ToolkitConfig;
import io.agentscope.core.tool.AgentTool;
import io.agentscope.core.tool.mcp.McpClientWrapper;
import com.md.agentplatform.server.environment.EnvironmentInstanceToolInterceptor;
import com.md.agentplatform.server.tool.environment.ListEnvironmentInstances;
import io.agentscope.extensions.mysql.state.MysqlAgentStateStore;
import io.agentscope.extensions.sandbox.kubernetes.KubernetesFilesystemSpec;
import io.agentscope.harness.agent.HarnessAgent;
import io.agentscope.harness.agent.IsolationScope;
import io.agentscope.harness.agent.filesystem.AbstractFilesystem;
import io.agentscope.harness.agent.memory.MemoryConfig;
import io.agentscope.harness.agent.memory.compaction.CompactionConfig;
import io.agentscope.harness.agent.memory.compaction.ToolResultEvictionConfig;
import io.agentscope.harness.agent.sandbox.snapshot.SandboxSnapshotSpec;
import io.agentscope.harness.agent.tool.SkillManageConfig;
import io.fabric8.kubernetes.client.KubernetesClient;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.context.ApplicationContext;
import org.springframework.stereotype.Component;
import reactor.core.scheduler.Schedulers;

import javax.sql.DataSource;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Function;
import java.util.function.Supplier;
import java.util.regex.Pattern;

/**
 * Agent 装配器 —— 由 {@link AgentDefinition} typed 字段直接调用框架 builder setter。
 *
 * <p>REACT 与 HARNESS 分两条装配链。新增框架参数 = AgentDefinition 加 typed 字段 +
 * 本类加一行 setter 调用 + {@link AgentDefinitionResolver} 加映射，无反射兜底。
 */
@Component
public class ConfigurableAgentBuilder {

    private static final Logger log = LoggerFactory.getLogger(ConfigurableAgentBuilder.class);

    /**
     * 状态表名白名单：字母 / 数字 / 下划线 / 连字符。
     *
     * <p>长度上限取 64 —— MySQL 表名上限就是这个数，放行一个超长的名字只会在建表时炸，
     * 不如在这里一次说清。连字符是允许的（框架会用反引号包标识符），反引号本身不允许。
     */
    private static final Pattern STATE_TABLE_PATTERN = Pattern.compile("[A-Za-z0-9_-]{1,64}");

    /** 无状态、可共享；框架会把它复制给 Harness 的子 Agent。 */
    private final BusinessErrorGuardMiddleware businessErrorGuard = new BusinessErrorGuardMiddleware();

    @Autowired
    private ApplicationContext applicationContext;

    @Autowired
    private AgentPlatformProperties platformProperties;

    @Autowired
    private SandboxProperties sandboxProperties;

    @Autowired
    private ContextProperties contextProperties;

    @Autowired
    private PlatformRuntimeProperties runtimeProperties;

    @Autowired
    private DataSource dataSource;

    @Autowired(required = false)
    @Qualifier("agentSandboxKubernetesClient")
    private KubernetesClient agentSandboxKubernetesClient;

    @Autowired(required = false)
    @Qualifier("agentSandboxSnapshotSpec")
    private SandboxSnapshotSpec agentSandboxSnapshotSpec;

    @Autowired(required = false)
    @Qualifier("agentSandboxExecutionGuard")
    private MysqlSandboxExecutionGuard agentSandboxExecutionGuard;

    /** session 复用版 SandboxClient；sandbox 关闭或显式关闭 session-reuse 时可为空。 */
    @Autowired(required = false)
    @Qualifier("agentSandboxClient")
    private SessionReusableKubernetesSandboxClient agentSandboxClient;

    /**
     * 全局运行过程记录中间件。本身无状态，可安全共享给所有 agent 与子 agent
     * （框架会把非 HarnessRuntimeMiddleware 的中间件复制给子 agent）。
     *
     * <p>改为容器注入：它现在依赖 AgentTraceRegistry（把各阶段写进调用链路观测表），
     * 自己 new 拿不到那个依赖。全局单例共享的语义不变。
     */
    @Autowired
    private AgentTraceRuntime runTraceMiddleware;

    @Autowired(required = false)
    private AgentLifecycleTraceMiddleware lifecycleTraceMiddleware;

    @Autowired(required = false)
    private AgentReasoningTraceMiddleware reasoningTraceMiddleware;

    @Autowired(required = false)
    private AgentActingTraceMiddleware actingTraceMiddleware;

    /** 框架确认/控制事件的独立采集中间件；与主 trace 中间件共享 RunState。 */
    @Autowired(required = false)
    private AgentControlEventTraceMiddleware controlEventTraceMiddleware;

    /** AgentScope 官方标准 OTel Span 中间件；SDK/Exporter 由 Spring 统一持有。 */
    @Autowired(required = false)
    private OtelTracingMiddleware otelTracingMiddleware;

    /** 工具目录：把工具组成员从 Spring bean 名映射成模型侧 @Tool 名。 */
    @Autowired
    private ToolCatalog toolCatalog;

    /** 统一把工具调用的可选 instance 参数透传给 EnvironmentRegistry。 */
    @Autowired(required = false)
    private EnvironmentInstanceToolInterceptor environmentInstanceToolInterceptor;

    /** 多实例发现工具：每个 Agent 都可读取安全的环境/实例清单。 */
    @Autowired(required = false)
    private ListEnvironmentInstances listEnvironmentInstances;

    @Autowired
    private WorkspaceConfigService workspaceConfigService;

    @Autowired
    private ChatAttachmentSandboxService chatAttachmentSandboxService;

    /** 将数据库 PermissionRule 编译为 AgentScope 权限上下文。 */
    @Autowired
    private RuleContextCompiler permissionCompiler;

    /** MCP 工厂：按名从控制面表（{@code md_mcp_server}）解析端点并建链。 */
    @Autowired
    private DbMcpClientFactory dbMcpClientFactory;

    /** 技能内容的唯一权威仓库（官方 MySQL 实现）；按名收窄后交给 builder。 */
    @Autowired
    private AgentSkillRepository skillContentRepository;

    /**
     * 模型解析入口（DB 优先、Bean 兜底）。
     *
     * <p>改造前这里是 {@code getBean(modelRef, Model.class)} 一句话，模型只能来自
     * application.yml 里的那一个全局 Bean。现在交由 {@link DbModelFactory} 解析：
     * {@code model_ref} 填 md_model.model_key，旧值（Bean 名）仍然可装配。
     */
    @Autowired
    private DbModelFactory modelFactory;

    /**
     * 唯一装配入口。subAgentResolver 由 AgentManager 提供（agents::get，支持运行时新建即路由）。
     *
     * <p>顺带在这里登记 agent 类型：观测中间件的回调只会拿到内层 ReActAgent
     * （原因见 {@link AgentTraceRuntime#agentKind(Agent)} 的实现），
     * 「这个 run 是 react 还是 harness」这件事只有装配期知道，登记与分派写在一处才不会漏。
     *
     * <p>登记放在 build 成功之后：build 抛异常时不该用新类型覆盖掉仍在服役的旧实例，
     * 否则一个装配失败就会把老 agent 的后续 run 全标错。
     *
     * <p><b>本方法可以在任何线程上被调用</b>（启动期是 main，页面发布/重载是 Netty 事件循环
     * 线程），内部的线程交接见 {@link #onAssemblyThread}。
     */
    public Agent build(AgentDefinition def, Function<String, Agent> subAgentResolver) {
        return build(def, subAgentResolver, name -> null);
    }

    /**
     * 带子 Agent 定义解析器的装配入口。
     *
     * <p>普通 ISOLATED 子 Agent 继续按名字复用全局注册实例；绑定为 SHARED 的 HARNESS
     * 子 Agent 需要在每次派发时基于自己的最新定义构建一个共享父工作区的运行实例。
     */
    public Agent build(
            AgentDefinition def,
            Function<String, Agent> subAgentResolver,
            Function<String, AgentDefinition> subAgentDefinitionResolver) {
        return onAssemblyThread(() -> {
            boolean harness = def.getType() == AgentDefinition.Type.HARNESS;
            Agent agent = harness
                    ? buildHarness(def, subAgentResolver, subAgentDefinitionResolver,
                    null, null)
                    : buildReact(def);
            runTraceMiddleware.registerAgentKind(def.getName(),
                    harness ? AgentTraceRun.AGENT_KIND_HARNESS : AgentTraceRun.AGENT_KIND_REACT);
            ContextPolicyResolver.EffectiveContextPolicy contextPolicy = contextPolicyOf(def);
            runTraceMiddleware.registerAgentContextPolicy(def.getName(),
                    contextPolicy.contextPolicyMode().name(), contextPolicy.maxContextTokens(),
                    contextPolicy.memoryFlush() == null
                            ? null : contextPolicy.memoryFlush().mode().name(),
                    contextPolicy.memoryFlush() == null
                            ? null : contextPolicy.memoryFlush().intervalMs());
            runTraceMiddleware.registerAgentResources(
                    def.getName(), def.getSkillNames(), def.getMcpNames());
            return agent;
        }, def.getName(), runtimeProperties);
    }

    private ContextPolicyResolver.EffectiveContextPolicy contextPolicyOf(AgentDefinition def) {
        Duration interval = contextProperties.getMemory().getDefaultFlushInterval();
        if (interval == null || interval.isZero() || interval.isNegative()) {
            throw new IllegalStateException(
                    "agent-platform.context.memory.default-flush-interval 必须大于 0");
        }
        return ContextPolicyResolver.resolve(def, interval.toMillis());
    }

    /**
     * 在「允许阻塞的线程」上执行装配，等它结束后把结果交回调用方。
     *
     * <h2>为什么必须有这一步（2026-09-24 的真实故障）</h2>
     * 装配过程会调用框架侧的 {@code Mono#block()}：MCP 握手（{@code DbMcpClientFactory}）、
     * Toolkit 注册 MCP 客户端（框架 {@code Toolkit.registration().apply()}）等。
     * 而 Reactor 在<b>事件循环线程</b>上调用 {@code block()} 会直接抛
     * {@code IllegalStateException: block()/blockFirst()/blockLast() are blocking,
     * which is not supported in thread reactor-http-nio-N} —— 框架内的 block() 我们改不了，
     * 只能保证装配不跑在那条线程上。
     *
     * <p>踩坑的入口是「页面发布 → 热装配」：{@code AgentController} 的 publish / reload 是同步
     * handler，跑在 Netty 事件循环线程上。于是同一份定义，启动期装配（main 线程）一切正常，
     * 页面发布出来的实例却少了全部 MCP 工具 —— 因为 {@code DbMcpClientFactory.resolveAll}
     * 把每个 MCP 的异常吞成一行 ERROR 后继续装配，agent 照样建成功，只有工具悄悄少了。
     *
     * <p>为什么放在这里而不是逐个控制器加 {@code subscribeOn(boundedElastic)}：装配入口只有一个，
     * 在这里交接对所有触发方（发布任何资源、重载、导入、启动）一次生效，将来新增入口也不会漏。
     * 代价是调用方在等结果期间被占住（控制面的人工操作，秒级，可接受）；要让事件循环彻底不阻塞，
     * 那是控制器层 {@code Mono.fromCallable(...).subscribeOn(boundedElastic())} 的整理
     * （约定见 {@code ModelController} §4），与本方法的正确性无关。
     */
    static <T> T onAssemblyThread(Supplier<T> work, String agentName) {
        return onAssemblyThread(work, agentName, new PlatformRuntimeProperties());
    }

    static <T> T onAssemblyThread(
            Supplier<T> work, String agentName, PlatformRuntimeProperties runtimeProperties) {
        if (!Schedulers.isInNonBlockingThread()) {
            // 启动期（main）与弹性线程：直接用当前线程，不做多余的线程搬运
            return work.get();
        }
        AtomicReference<T> value = new AtomicReference<>();
        AtomicReference<Throwable> error = new AtomicReference<>();
        CountDownLatch done = new CountDownLatch(1);
        Schedulers.boundedElastic().schedule(() -> {
            try {
                value.set(work.get());
            } catch (Throwable t) {
                error.set(t);
            } finally {
                done.countDown();
            }
        });
        try {
            long timeoutMs = runtimeProperties.getAgent().getAssemblyTimeout().toMillis();
            if (!done.await(timeoutMs, TimeUnit.MILLISECONDS)) {
                throw new IllegalStateException("装配超时（" + timeoutMs + "ms）: " + agentName);
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException("装配被中断: " + agentName, e);
        }
        Throwable failure = error.get();
        if (failure != null) {
            // 原样抛出：AgentManager / ControlPlanePublishService 的异常处理依赖异常类型与消息
            if (failure instanceof RuntimeException runtime) {
                throw runtime;
            }
            if (failure instanceof Error err) {
                throw err;
            }
            throw new IllegalStateException("装配失败: " + agentName, failure);
        }
        return value.get();
    }

    // ==================== REACT ====================

    private Agent buildReact(AgentDefinition def) {
        validateTools(def);
        ContextPolicyResolver.EffectiveContextPolicy contextPolicy = contextPolicyOf(def);
        CompiledAgentPermission permission = permissionCompiler.compile(def);
        var model = modelFactory.resolve(def.getModelRef());
        ReActAgent.Builder builder = ReActAgent.builder()
                .name(def.getName())
                .model(model)
                .toolkit(buildToolkit(def, permission))
                .permissionContext(permission.context());

        if (notBlank(def.getDescription())) {
            builder.description(def.getDescription());
        }
        if (notBlank(def.getSysPrompt())) {
            builder.sysPrompt(def.getSysPrompt());
        }
        AgentSkillRepository repo = resolveSkillRepository(def);
        if (repo != null) {
            builder.skillRepository(repo);
        }
        applyStateStore(builder, def);
        applyTuning(builder, def);
        applyTrace(builder);
        builder.middleware(businessErrorGuard);
        if (contextPolicy.reactGuardEnabled()) {
            builder.middleware(new ReactContextGuardMiddleware(
                    model, contextPolicy.maxContextTokens(), contextProperties.getReact()));
        }
        Agent agent = builder.build();
        preRegisterRuntimeSkillTool(agent, def, repo);
        permissionCompiler.publishRuntimeContext(def.getName(), permission.context());
        return agent;
    }

    // ==================== HARNESS ====================

    private Agent buildHarness(
            AgentDefinition def,
            Function<String, Agent> subAgentResolver,
            Function<String, AgentDefinition> subAgentDefinitionResolver,
            AbstractFilesystem sharedFilesystem,
            Path sharedWorkspace) {
        validateTools(def);
        ContextPolicyResolver.EffectiveContextPolicy contextPolicy = contextPolicyOf(def);
        CompiledAgentPermission permission = permissionCompiler.compile(def);
        Path resolvedWorkspace = sharedWorkspace != null
                ? sharedWorkspace
                : Path.of(platformProperties.getWorkspaceRoot(), resolveHarnessWorkspace(def));
        HarnessAgent.Builder builder = HarnessAgent.builder()
                .name(def.getName())
                .workspace(resolvedWorkspace)
                .model(modelFactory.resolve(def.getModelRef()))
                .permissionContext(permission.context());

        if (sharedFilesystem != null) {
            builder.abstractFilesystem(sharedFilesystem);
            log.info("[Agent] {} 作为 SHARED 子 Agent 复用父 Agent 文件系统，不申请独立沙箱",
                    def.getName());
        } else {
            applyFilesystem(builder, def);
        }

        // 工具 bean / MCP 任一非空，或平台为 HARNESS 自动注入产物工具时，显式构建 toolkit。
        // 注意：e2 等纯编排 HARNESS 没有直接工具，但必须有 artifact-upload-file 才能把
        // 沙箱内生成的文件上传到 TOS；HarnessAgent 会把 memory/filesystem/subagent 等内置工具
        // 注册到这个 toolkit 上，不会因为传入自定义 toolkit 而丢失。普通 REACT Agent 不注入产物工具。
        if (hasToolkit(def) || applicationContext.containsBean("artifactExportTool")) {
            builder.toolkit(buildToolkit(def, permission));
        }
        if (notBlank(def.getDescription())) {
            builder.description(def.getDescription());
        }
        if (notBlank(def.getSysPrompt())) {
            builder.sysPrompt(def.getSysPrompt());
        }
        AgentSkillRepository repo = resolveSkillRepository(def);
        if (repo != null) {
            builder.skillRepository(repo);
        }
        applyStateStore(builder, def);
        applyTuning(builder, def, contextPolicy);
        applyTrace(builder, def);
        builder.middleware(businessErrorGuard);
        Map<String, AtomicReference<AbstractFilesystem>> sharedFilesystemRefs =
                new LinkedHashMap<>();
        for (String subAgentName : def.getSubAgents()) {
            String workspaceMode = def.getSubAgentWorkspaceModes()
                    .getOrDefault(subAgentName, "ISOLATED");
            if ("SHARED".equalsIgnoreCase(workspaceMode)
                    && sandboxProperties.isEnabled()
                    && sharedFilesystem == null) {
                AtomicReference<AbstractFilesystem> filesystemRef = new AtomicReference<>();
                sharedFilesystemRefs.put(subAgentName, filesystemRef);
                builder.subagentFactory(subAgentName, ignored -> {
                    AbstractFilesystem parentFilesystem = filesystemRef.get();
                    AgentDefinition childDef = subAgentDefinitionResolver.apply(subAgentName);
                    if (parentFilesystem == null
                            || childDef == null
                            || childDef.getType() != AgentDefinition.Type.HARNESS) {
                        return subAgentResolver.apply(subAgentName);
                    }
                    return buildHarness(
                            childDef,
                            subAgentResolver,
                            subAgentDefinitionResolver,
                            parentFilesystem,
                            resolvedWorkspace);
                });
            } else {
                builder.subagentFactory(subAgentName, subAgentResolver);
            }
        }
        Agent agent = builder.build();
        if (!sharedFilesystemRefs.isEmpty() && agent instanceof HarnessAgent harness
                && harness.getWorkspaceManager() != null) {
            AbstractFilesystem parentFilesystem =
                    harness.getWorkspaceManager().getFilesystem();
            if (parentFilesystem == null) {
                throw new IllegalStateException(
                        "Agent " + def.getName() + " 配置了 SHARED 子 Agent，但父文件系统未初始化");
            }
            sharedFilesystemRefs.values().forEach(ref -> ref.set(parentFilesystem));
            log.info("[Agent] {} 绑定 SHARED 子 Agent: {}（复用父 SandboxBackedFilesystem）",
                    def.getName(), sharedFilesystemRefs.keySet());
        }
        preRegisterRuntimeSkillTool(agent, def, repo);
        permissionCompiler.publishRuntimeContext(def.getName(), permission.context());
        return agent;
    }

    /**
     * 在装配期提前注册动态 Skill 的运行时加载工具，避开框架 2.1.0-beta2 的并发首注册竞态。
     *
     * <p>{@code DynamicSkillMiddleware#onSystemPrompt} 每次调用都会先检查工具是否存在，再
     * 注册 {@code load_skill_through_path}。同一子 Agent 被 Harness 并行派发两次时，两个线程
     * 可能同时通过检查，随后第二个线程在 {@code Toolkit} 里触发“已注册且不可覆盖”异常，
     * 表现为一个子任务不明原因失败。该工具本身按 {@code RuntimeContext} 解析当前会话的
     * SkillBox，可以在多个并发调用间安全共享；装配期先注册后，运行时检查直接短路，竞态消失。
     */
    private void preRegisterRuntimeSkillTool(
            Agent agent,
            AgentDefinition def,
            AgentSkillRepository repo) {
        if (repo == null || Boolean.FALSE.equals(def.getDynamicSkillsEnabled())) {
            return;
        }
        Toolkit toolkit = agent.getToolkit();
        if (toolkit == null) {
            return;
        }
        try {
            // registerSkillTools 不使用实例字段；构造一个空中间件只是调用其公开注册入口。
            new DynamicSkillMiddleware(List.of(), false).registerSkillTools(toolkit);
        } catch (RuntimeException e) {
            // 预注册只是并发保护，失败时保持框架原本的运行时注册路径，不在启动期阻断装配。
            log.warn("[Agent] {} 预注册动态 Skill 加载工具失败，将退回运行时注册: {}",
                    def.getName(), e.toString());
        }
    }

    // ==================== HARNESS 文件后端 ====================

    /**
     * 工作区文件后端装配。
     *
     * <p><b>Sandbox 开启</b>：工作区在 Sandbox {@code /workspace}，释放后进 TOS 快照。
     *
     * <p><b>Sandbox 关闭</b>：走框架默认的本地文件系统，直接使用宿主机工作区。
     * MySQL 不再承载工作区文件正文。库存量里的 {@code fs_backend=REMOTE} 视为历史值，
     * 在沙箱关闭时按 LOCAL 处理，避免升级后已有 Agent 无法装配。
     */
    private void applyFilesystem(HarnessAgent.Builder builder, AgentDefinition def) {
        if (sandboxProperties.isEnabled()) {
            applySandboxFilesystem(builder, def);
            return;
        }
        if ("REMOTE".equalsIgnoreCase(def.getFsBackend())) {
            log.warn("[Agent] {} 的 fs_backend=REMOTE 已废弃，MySQL 工作区 KV 不再启用；按 LOCAL 装配",
                    def.getName());
        }
    }

    private void applySandboxFilesystem(HarnessAgent.Builder builder, AgentDefinition def) {
        requireSandboxBean(agentSandboxKubernetesClient, "agentSandboxKubernetesClient");
        requireSandboxBean(agentSandboxSnapshotSpec, "agentSandboxSnapshotSpec");
        requireSandboxBean(agentSandboxExecutionGuard, "agentSandboxExecutionGuard");

        KubernetesFilesystemSpec sandbox = new KubernetesFilesystemSpec()
                .kubernetesClient(agentSandboxKubernetesClient)
                .namespace(sandboxProperties.getNamespace())
                .warmPoolName(sandboxProperties.getWarmPoolName())
                .workspaceRoot(sandboxProperties.getWorkspaceRoot())
                .fileApiBaseDir(sandboxProperties.getFileApiBaseDir())
                .serverPort(sandboxProperties.getServerPort())
                .snapshotSpec(agentSandboxSnapshotSpec);

        IsolationScope isolationScope = isolationScopeOf(def);
        sandbox.isolationScope(isolationScope);
        sandbox.executionGuard(agentSandboxExecutionGuard.scopedToAgent(def.getName()));
        sandbox.workspaceProjectionEnabled(true);
        sandbox.workspaceProjectionRoots(sandboxProperties.getWorkspaceProjectionRoots());
        if (sandboxProperties.isSessionReuse()) {
            requireSandboxBean(agentSandboxClient, "agentSandboxClient");
            sandbox.client(agentSandboxClient);
        }
        if (notBlank(sandboxProperties.getRouterUrl())) {
            sandbox.apiUrl(sandboxProperties.getRouterUrl().trim());
        }
        builder.filesystem(sandbox);
        log.info("[Agent] {} Harness 文件后端 = SANDBOX（ns={}, pool={}, scope={}, reuse={}, router={}）",
                def.getName(),
                sandboxProperties.getNamespace(),
                sandboxProperties.getWarmPoolName(),
                isolationScope,
                sandboxProperties.isSessionReuse(),
                notBlank(sandboxProperties.getRouterUrl())
                        ? sandboxProperties.getRouterUrl() : "port-forward");
        if ("REMOTE".equalsIgnoreCase(def.getFsBackend())) {
            log.warn("[Agent] {} 的 fs_backend=REMOTE 已废弃，当前由全局 Sandbox 接管", def.getName());
        }
    }

    private IsolationScope isolationScopeOf(AgentDefinition def) {
        if (def.getIsolationScope() != null && !def.getIsolationScope().isBlank()) {
            try {
                return IsolationScope.valueOf(
                        def.getIsolationScope().trim().toUpperCase(java.util.Locale.ROOT));
            } catch (IllegalArgumentException error) {
                throw new IllegalStateException(
                        "Agent " + def.getName() + " 的 isolation-scope 非法: "
                                + def.getIsolationScope(), error);
            }
        }
        return sandboxProperties.getIsolationScope();
    }

    private static void requireSandboxBean(Object bean, String beanName) {
        if (bean == null) {
            throw new IllegalStateException(
                    "agent-platform.sandbox.enabled=true，但缺少 Bean: " + beanName);
        }
    }

    // ==================== 共用参数 ====================

    private void applyStateStore(ReActAgent.Builder builder, AgentDefinition def) {
        AgentStateStore store = resolveStateStore(def);
        if (store != null) {
            builder.stateStore(store);
        }
    }

    /**
     * HARNESS 的状态存储。
     *
     * <p>AgentScope 2.1 beta2 默认开启原生 Thread Journal，但它要求文件系统实现
     * {@code journalStorage()}；当前 HARNESS 使用的 {@code SandboxBackedFilesystem}
     * 不提供 durable session storage，开启后每次读取会话状态都会直接抛异常。
     *
     * <p>原生 Journal 仍处于 beta 阶段，本平台暂时统一关闭，继续使用 MySQL
     * {@code AgentStateStore} 保存会话状态快照。
     */
    private void applyStateStore(HarnessAgent.Builder builder, AgentDefinition def) {
        builder.journalEnabled(false);
        AgentStateStore store = resolveStateStore(def, sandboxProperties.isEnabled());
        if (store != null) {
            builder.stateStore(store);
        }
    }

    /**
     * 运行过程记录：所有 agent 无条件挂载，等价于 hook 时代的全局兜底
     * （框架没有 addSystemMiddleware 之类的全局注册口，本类是所有 agent 的唯一装配入口）。
     *
     * <p>在 {@code build()} 之前注册 ⇒ 排在框架内建中间件之前 ⇒ 位于链最外层，
     * 因此 {@code onAgent} 看到的是压缩、上下文注入之前的原始输入。
     */
    private void applyTrace(ReActAgent.Builder builder) {
        if (lifecycleTraceMiddleware != null) builder.middleware(lifecycleTraceMiddleware);
        if (reasoningTraceMiddleware != null) builder.middleware(reasoningTraceMiddleware);
        if (actingTraceMiddleware != null) builder.middleware(actingTraceMiddleware);
        if (controlEventTraceMiddleware != null) {
            builder.middleware(controlEventTraceMiddleware);
        }
        if (otelTracingMiddleware != null) {
            builder.middleware(otelTracingMiddleware);
        }
    }

    private void applyTrace(HarnessAgent.Builder builder) {
        if (lifecycleTraceMiddleware != null) builder.middleware(lifecycleTraceMiddleware);
        if (reasoningTraceMiddleware != null) builder.middleware(reasoningTraceMiddleware);
        if (actingTraceMiddleware != null) builder.middleware(actingTraceMiddleware);
        if (controlEventTraceMiddleware != null) {
            builder.middleware(controlEventTraceMiddleware);
        }
        if (otelTracingMiddleware != null) {
            builder.middleware(otelTracingMiddleware);
        }
    }

    private void applyTrace(HarnessAgent.Builder builder, AgentDefinition def) {
        if (lifecycleTraceMiddleware != null) builder.middleware(lifecycleTraceMiddleware);
        if (reasoningTraceMiddleware != null) builder.middleware(reasoningTraceMiddleware);
        if (actingTraceMiddleware != null) builder.middleware(actingTraceMiddleware);
        if (controlEventTraceMiddleware != null) {
            builder.middleware(controlEventTraceMiddleware);
        }
        if (otelTracingMiddleware != null) {
            builder.middleware(otelTracingMiddleware);
        }
        builder.middleware(new WorkspaceConfigSyncMiddleware(
                workspaceConfigService, def.getName(), chatAttachmentSandboxService));
    }

    /**
     * 调优参数装配。框架侧 maxIters/enableMetaTool 等是原始类型，AgentDefinition 里是包装类型，
     * 须判空再拆箱；仅装配当前 builder 支持的字段。REACT 与 HARNESS 的 builder 类型互不继承、
     * 又不共享接口，共有参数在两条链重复 typed 调用（可接受的小幅重复，换取编译期类型安全）。
     */
    private void applyTuning(ReActAgent.Builder builder, AgentDefinition def) {

        if (def.getMaxIters() != null) {
            builder.maxIters(def.getMaxIters());
        }
        if (def.getMaxRetries() != null) {
            builder.maxRetries(def.getMaxRetries());
        }
        if (notBlank(def.getDefaultSessionId())) {
            builder.defaultSessionId(def.getDefaultSessionId());
        }
        if (def.getEnableMetaTool() != null) {
            builder.enableMetaTool(def.getEnableMetaTool());
        }
        if (def.getEnablePendingToolRecovery() != null) {
            builder.enablePendingToolRecovery(def.getEnablePendingToolRecovery());
        }
        // 多中间件按声明顺序逐个注册：框架按注册顺序包洋葱，顺序即执行先后
        for (String middlewareBean : def.getMiddleware()) {
            MiddlewareBase configured = configuredMiddleware(middlewareBean);
            if (configured != null) {
                builder.middleware(configured);
            }
        }
        if (def.getCheckRunning() != null) {
            builder.checkRunning(def.getCheckRunning());
        }
        if (def.getEnableTaskList() != null) {
            builder.enableTaskList(def.getEnableTaskList());
        }
        if (def.getStopOnReject() != null) {
            builder.stopOnReject(def.getStopOnReject());
        }
        if (notBlank(def.getFallbackModelRef())) {
            builder.fallbackModel(modelFactory.resolve(def.getFallbackModelRef()));
        }
        if (def.getDynamicSkillsEnabled() != null) {
            builder.dynamicSkillsEnabled(def.getDynamicSkillsEnabled());
        }
        if (def.getSkillCodeExecutionEnabled() != null) {
            builder.skillCodeExecutionEnabled(def.getSkillCodeExecutionEnabled());
        }
        if (notBlank(def.getSkillWorkDir())) {
            builder.skillWorkDir(Path.of(platformProperties.getWorkspaceRoot(), def.getSkillWorkDir()));
        }
        // 状态冲突策略：列里存字符串（OVERWRITE / FAIL / APPEND_MERGE）。
        // 非法值直接抛而不是降级 —— 这是个"配错了会静默改状态合并行为"的项，必须让它响
        if (notBlank(def.getConflictPolicy())) {
            builder.conflictPolicy(ConflictPolicy.valueOf(def.getConflictPolicy().trim().toUpperCase()));
        }
    }

    private void applyTuning(
            HarnessAgent.Builder builder,
            AgentDefinition def,
            ContextPolicyResolver.EffectiveContextPolicy contextPolicy) {
        if (def.getMaxIters() != null) {
            builder.maxIters(def.getMaxIters());
        }
        if (def.getMaxRetries() != null) {
            builder.maxRetries(def.getMaxRetries());
        }
        if (notBlank(def.getDefaultSessionId())) {
            builder.defaultSessionId(def.getDefaultSessionId());
        }
        if (def.getEnableMetaTool() != null) {
            builder.enableMetaTool(def.getEnableMetaTool());
        }
        if (def.getEnablePendingToolRecovery() != null) {
            builder.enablePendingToolRecovery(def.getEnablePendingToolRecovery());
        }
        // 多中间件按声明顺序逐个注册：框架按注册顺序包洋葱，顺序即执行先后
        for (String middlewareBean : def.getMiddleware()) {
            MiddlewareBase configured = configuredMiddleware(middlewareBean);
            if (configured != null) {
                builder.middleware(configured);
            }
        }
        if (def.getCheckRunning() != null) {
            builder.checkRunning(def.getCheckRunning());
        }
        if (def.getEnableTaskList() != null) {
            builder.enableTaskList(def.getEnableTaskList());
        }
        if (def.getStopOnReject() != null) {
            builder.stopOnReject(def.getStopOnReject());
        }
        if (notBlank(def.getFallbackModelRef())) {
            builder.fallbackModel(modelFactory.resolve(def.getFallbackModelRef()));
        }
        if (notBlank(def.getAgentId())) {
            builder.agentId(def.getAgentId());
        }
        if (notBlank(def.getEnvironment())) {
            builder.environment(def.getEnvironment());
        }
        if (notBlank(def.getEnvironmentMemory())) {
            builder.environmentMemory(def.getEnvironmentMemory());
        }
        // project-global-skills-dir 不再接线：技能内容的唯一来源是按 skill-names 从 MySQL 解析，
        // 文件目录只作为历史数据保留，不参与装配。
        if (contextPolicy.maxContextTokens() != null) {
            builder.maxContextTokens(contextPolicy.maxContextTokens());
        }
        if (def.getEnableAgentTracingLog() != null) {
            builder.enableAgentTracingLog(def.getEnableAgentTracingLog());
        }
        if (def.getSkillsEnabled() != null) {
            builder.skillsEnabled(def.getSkillsEnabled());
        }
        if (!def.getEnableSkills().isEmpty()) {
            builder.enableSkills(def.getEnableSkills().toArray(new String[0]));
        }
        if (!def.getDisableSkills().isEmpty()) {
            builder.disableSkills(def.getDisableSkills().toArray(new String[0]));
        }
        if (def.getEnablePlanMode() != null) {
            builder.enablePlanMode(def.getEnablePlanMode());
        }
        if (notBlank(def.getPlanFileDirectory())) {
            builder.planFileDirectory(def.getPlanFileDirectory());
        }
        if (def.getPlanModeAllowShell() != null) {
            builder.allowShellInPlanMode(def.getPlanModeAllowShell());
        }
        if (def.getUseLegacyXmlWorkspaceContext() != null) {
            builder.useLegacyXmlWorkspaceContext(def.getUseLegacyXmlWorkspaceContext());
        }
        applyAdditionalContextFiles(builder, def);
        applySkillManageTool(builder, def);
        applyDisableFlags(builder, def);
        applyMemory(builder, def, contextPolicy);
    }

    private String resolveHarnessWorkspace(AgentDefinition def) {
        return (def.getWorkspace() != null && !def.getWorkspace().isBlank())
                ? def.getWorkspace().trim() : "harness/" + def.getName();
    }

    // ==================== HARNESS 扩展装配（压缩 / 记忆 / 驱逐 / 三态开关） ====================

    /** 附加上下文文件：逐个透传（框架侧是追加语义，可多次调用）。 */
    private void applyAdditionalContextFiles(HarnessAgent.Builder builder, AgentDefinition def) {
        for (String file : def.getAdditionalContextFiles()) {
            if (notBlank(file)) {
                builder.additionalContextFile(file.trim());
            }
        }
    }

    /**
     * 技能管理工具（让 agent 自己起草 / 晋升技能）。
     *
     * <p>配置项存在即视为开启：页面上填了 drafts-dir 却因为开关没勾而不生效，
     * 是典型的"配了看不出效果"。开关字段只在<b>没有配置</b>时才单独生效。
     */
    private void applySkillManageTool(HarnessAgent.Builder builder, AgentDefinition def) {
        Map<String, Object> raw = def.getSkillManageConfig();
        if (raw != null && !raw.isEmpty()) {
            SkillManageConfig.Builder cfg = SkillManageConfig.builder();
            if (raw.get("autoPromote") instanceof Boolean b) {
                cfg.autoPromote(b);
            }
            if (raw.get("securityScan") instanceof Boolean b) {
                cfg.securityScan(b);
            }
            if (raw.get("draftsDir") instanceof String s && notBlank(s)) {
                cfg.draftsDir(s);
            }
            if (raw.get("mainDir") instanceof String s && notBlank(s)) {
                cfg.mainDir(s);
            }
            builder.enableSkillManageTool(cfg.build());
            return;
        }
        if (def.getSkillManageToolEnabled() != null) {
            builder.enableSkillManageTool(def.getSkillManageToolEnabled());
        }
    }

    /**
     * 13 个 {@code disableXxx()} 三态开关。
     *
     * <p>三态语义：{@code TRUE} = 调 {@code disableXxx()}；{@code FALSE} = 显式要求开启；
     * {@code null} = 未设置。后两者在这里都是「不调用任何方法」——
     * 框架这批开关的默认值各不相同（有的默认开、有的默认关），所以「显式开启」的唯一正确表达
     * 就是「什么都不做，用框架默认」，不能自作主张传 false。
     *
     * <p>这也是页面必须能区分 null 与 false 的原因（设计文档 §10.4）：
     * 否则会把「当次框架默认值」写死进库，将来框架改默认值，库里还留着旧语义。
     */
    private void applyDisableFlags(HarnessAgent.Builder builder, AgentDefinition def) {
        if (Boolean.TRUE.equals(def.getDisableFilesystemTools())) {
            builder.disableFilesystemTools();
        }
        if (Boolean.TRUE.equals(def.getDisableShellTool())) {
            builder.disableShellTool();
        }
        if (Boolean.TRUE.equals(def.getDisableMemoryTools())) {
            builder.disableMemoryTools();
        }
        if (Boolean.TRUE.equals(def.getDisableMemoryHooks())) {
            builder.disableMemoryHooks();
        }
        if (Boolean.TRUE.equals(def.getDisableTranscript())) {
            builder.disableTranscript();
        }
        if (Boolean.TRUE.equals(def.getDisableSessionPersistence())) {
            builder.disableSessionPersistence();
        }
        if (Boolean.TRUE.equals(def.getDisableWorkspaceContext())) {
            builder.disableWorkspaceContext();
        }
        if (Boolean.TRUE.equals(def.getDisableAtPathExpansion())) {
            builder.disableAtPathExpansion();
        }
        if (Boolean.TRUE.equals(def.getDisableSubagents())) {
            builder.disableSubagents();
        }
        if (Boolean.TRUE.equals(def.getDisableDynamicSubagents())) {
            builder.disableDynamicSubagents();
        }
        if (Boolean.TRUE.equals(def.getDisableDynamicSkills())) {
            builder.disableDynamicSkills();
        }
        // disable_default_workspace_skills 刻意不在这里接线：HARNESS 的技能来源统一由
        // applySkillSourcePolicy 决定（无条件关闭工作区技能扫描），DB 字段对 HARNESS 已无意义。
        if (Boolean.TRUE.equals(def.getDisableToolsConfig())) {
            builder.disableToolsConfig();
        }
    }

    /** 上下文压缩 / 记忆 / 工具结果驱逐 —— 三块同属"上下文怎么收敛"，一起装配。 */
    private void applyMemory(
            HarnessAgent.Builder builder,
            AgentDefinition def,
            ContextPolicyResolver.EffectiveContextPolicy policy) {
        applyCompaction(builder, def, policy);
        applyMemoryConfig(builder, def, policy);
        applyToolResultEviction(builder, def, policy);
    }

    /**
     * 上下文压缩。
     *
     * <p>三条互斥路径，顺序不能颠倒：
     * <ol>
     *   <li>{@code compaction-disabled=true} → 只调 {@code disableCompaction()}，
     *       后面那批阈值<b>全部忽略</b>（框架侧 disable 优先，传了也不生效）；</li>
     *   <li>没有任何阈值 → <b>什么都不传</b>，让框架用自己的默认 config。
     *       这里如果自作主张传一个空 builder，等于把框架默认值抄进我们的代码，框架升级就漂移；</li>
     *   <li>有阈值 → 建 builder，只 set 显式配过的项（builder 未 set 的字段保持框架默认）。</li>
     * </ol>
     */
    private void applyCompaction(
            HarnessAgent.Builder builder,
            AgentDefinition def,
            ContextPolicyResolver.EffectiveContextPolicy policy) {
        if (policy.compactionDisabled()) {
            builder.disableCompaction();
            return;
        }
        if (!policy.compactionConfigured()) {
            return;
        }
        CompactionConfig.Builder cfg = CompactionConfig.builder();
        if (def.getTriggerMessages() != null) {
            cfg.triggerMessages(def.getTriggerMessages());
        }
        if (def.getTriggerTokens() != null) {
            cfg.triggerTokens(def.getTriggerTokens());
        }
        if (def.getReserved() != null) {
            cfg.reserved(def.getReserved());
        }
        if (def.getKeepMessages() != null) {
            cfg.keepMessages(def.getKeepMessages());
        }
        if (def.getKeepTokens() != null) {
            cfg.keepTokens(def.getKeepTokens());
        }
        if (def.getKeepTokensMin() != null) {
            cfg.keepTokensMin(def.getKeepTokensMin());
        }
        if (def.getKeepTokensMax() != null) {
            cfg.keepTokensMax(def.getKeepTokensMax());
        }
        if (def.getKeepTokensRatio() != null) {
            cfg.keepTokensRatio(def.getKeepTokensRatio().doubleValue());
        }
        if (notBlank(def.getSummaryPrompt())) {
            cfg.summaryPrompt(def.getSummaryPrompt());
        }
        if (def.getFlushBeforeCompact() != null) {
            cfg.flushBeforeCompact(def.getFlushBeforeCompact());
        }
//        if (def.getOffloadBeforeCompact() != null) {
//            cfg.offloadBeforeCompact(def.getOffloadBeforeCompact());
//        }
        if (notBlank(policy.compactionModelRef())) {
            cfg.model(modelFactory.resolve(policy.compactionModelRef()));
        }
        CompactionConfig.TruncateArgsConfig truncate = buildTruncateArgs(def.getTruncateArgs());
        if (truncate != null) {
            cfg.truncateArgs(truncate);
        }
        CompactionConfig.PruneConfig prune = buildPrune(def.getPrune());
        if (prune != null) {
            cfg.prune(prune);
        }
        builder.compaction(cfg.build());
    }

    /** {@code TruncateArgsConfig}：JSON 列 → 框架内部类。全空返回 null，交给调用方走"什么都不传"。 */
    private static CompactionConfig.TruncateArgsConfig buildTruncateArgs(Map<String, Object> raw) {
        if (raw == null || raw.isEmpty()) {
            return null;
        }
        CompactionConfig.TruncateArgsConfig.TruncateArgsBuilder cfg =
                CompactionConfig.TruncateArgsConfig.builder();
        Integer v;
        if ((v = intOf(raw, "triggerMessages")) != null) {
            cfg.triggerMessages(v);
        }
        if ((v = intOf(raw, "triggerTokens")) != null) {
            cfg.triggerTokens(v);
        }
        if ((v = intOf(raw, "keepMessages")) != null) {
            cfg.keepMessages(v);
        }
        if ((v = intOf(raw, "keepTokens")) != null) {
            cfg.keepTokens(v);
        }
        if ((v = intOf(raw, "maxArgLength")) != null) {
            cfg.maxArgLength(v);
        }
        if (raw.get("truncationText") instanceof String s && notBlank(s)) {
            cfg.truncationText(s);
        }
        return cfg.build();
    }

    /** {@code PruneConfig}：JSON 列 → 框架内部类，语义同 {@link #buildTruncateArgs(Map)}。 */
    private static CompactionConfig.PruneConfig buildPrune(Map<String, Object> raw) {
        if (raw == null || raw.isEmpty()) {
            return null;
        }
        CompactionConfig.PruneConfig.PruneBuilder cfg = CompactionConfig.PruneConfig.builder();
        Integer v;
        if ((v = intOf(raw, "protectTokens")) != null) {
            cfg.protectTokens(v);
        }
        if ((v = intOf(raw, "minimumTokens")) != null) {
            cfg.minimumTokens(v);
        }
        if ((v = intOf(raw, "maxOutputChars")) != null) {
            cfg.maxOutputChars(v);
        }
        if (raw.get("excludedTools") instanceof List<?> list) {
            Set<String> names = new LinkedHashSet<>();
            for (Object item : list) {
                if (item != null) {
                    names.add(String.valueOf(item));
                }
            }
            cfg.excludedTools(names);
        }
        return cfg.build();
    }

    /** 记忆整理配置。与压缩同样的三种情形：没配就不传。 */
    private void applyMemoryConfig(
            HarnessAgent.Builder builder,
            AgentDefinition def,
            ContextPolicyResolver.EffectiveContextPolicy policy) {
        if (!policy.memoryConfigured()) {
            return;
        }
        MemoryConfig.Builder cfg = MemoryConfig.builder();
        if (notBlank(policy.memoryModelRef())) {
            cfg.model(modelFactory.resolve(policy.memoryModelRef()));
        }
        if (notBlank(def.getFlushPrompt())) {
            cfg.flushPrompt(def.getFlushPrompt());
        }
        if (notBlank(def.getConsolidationPrompt())) {
            cfg.consolidationPrompt(def.getConsolidationPrompt());
        }
        if (def.getConsolidationMaxTokens() != null) {
            cfg.consolidationMaxTokens(def.getConsolidationMaxTokens());
        }
        if (def.getConsolidationMinGapMs() != null) {
            cfg.consolidationMinGap(Duration.ofMillis(def.getConsolidationMinGapMs()));
        }
        if (def.getDailyFileRetentionDays() != null) {
            cfg.dailyFileRetentionDays(def.getDailyFileRetentionDays());
        }
//        if (def.getSessionRetentionDays() != null) {
//            cfg.sessionRetentionDays(def.getSessionRetentionDays());
//        }
        MemoryConfig.FlushTrigger trigger = toFlushTrigger(policy.memoryFlush());
        if (trigger != null) {
            cfg.flushTrigger(trigger);
        }
        builder.memory(cfg.build());
    }

    private static MemoryConfig.FlushTrigger toFlushTrigger(ContextPolicyResolver.MemoryFlush flush) {
        if (flush == null) {
            return null;
        }
        return switch (flush.mode()) {
            case ALWAYS -> MemoryConfig.FlushTrigger.always();
            case NEVER -> MemoryConfig.FlushTrigger.never();
            case THROTTLED -> MemoryConfig.FlushTrigger.throttled(Duration.ofMillis(flush.intervalMs()));
        };
    }

    /** 工具结果驱逐：大结果转存到磁盘、上下文只留预览。关掉与没配同样是两条路径。 */
    private void applyToolResultEviction(
            HarnessAgent.Builder builder,
            AgentDefinition def,
            ContextPolicyResolver.EffectiveContextPolicy policy) {
        if (policy.evictionDisabled()) {
            builder.disableToolResultEviction();
            return;
        }
        if (!policy.evictionConfigured()) {
            return;
        }
        ToolResultEvictionConfig.Builder cfg = ToolResultEvictionConfig.builder();
        if (def.getEvictMaxResultChars() != null) {
            cfg.maxResultChars(def.getEvictMaxResultChars());
        }
        if (def.getEvictPreviewChars() != null) {
            cfg.previewChars(def.getEvictPreviewChars());
        }
        if (notBlank(def.getEvictPath())) {
            cfg.evictionPath(def.getEvictPath());
        }
        if (!def.getEvictExcludedTools().isEmpty()) {
            cfg.excludedToolNames(new LinkedHashSet<>(def.getEvictExcludedTools()));
        }
        builder.toolResultEviction(cfg.build());
    }

    /** JSON 列里的数字统一按 {@link Number} 取（Jackson 反序列化可能是 Integer / Long / Double）。 */
    private static Integer intOf(Map<String, Object> raw, String key) {
        Object value = raw.get(key);
        return value instanceof Number n ? n.intValue() : null;
    }

    // ==================== 解析 ====================

    private void validateTools(AgentDefinition def) {
        for (String toolName : def.getTools()) {
            if (!applicationContext.containsBean(toolName)) {
                throw new IllegalStateException(
                        "Agent [" + def.getName() + "] 引用的工具 bean 不存在: " + toolName);
            }
        }
    }

    /** 工具集 = Spring 工具 bean + MCP 远端工具（MCP 名与 skills 同源，按名解析）。 */
    Toolkit buildToolkit(AgentDefinition def, CompiledAgentPermission permission) {
        Toolkit toolkit = environmentInstanceToolInterceptor == null
                ? new Toolkit()
                : new Toolkit(ToolkitConfig.builder()
                        .interceptor(environmentInstanceToolInterceptor)
                        .build());
        Toolkit discovered = new Toolkit();
        Map<String, List<ToolMeta>> toolsByBean = toolCatalog.groupedByBeanName();
        List<String> effectiveTools = effectiveTools(def);
        for (String name : effectiveTools) {
            discovered.registerTool(getBean(name, Object.class));
        }
        for (String beanName : effectiveTools) {
            for (ToolMeta meta : toolsByBean.getOrDefault(beanName, List.of())) {
                AgentTool delegate = discovered.getTool(meta.name());
                if (delegate == null) {
                    continue;
                }
                List<String> parameterRules =
                        permission.parameterRuleContents().getOrDefault(meta.name(), List.of());
                toolkit.registerAgentTool(
                        parameterRules.isEmpty() || meta.kind() == ToolDefinitionKind.AGENT_TOOL
                        ? delegate
                        : new PermissionAwareTool(delegate));
            }
        }
        if (listEnvironmentInstances != null
                && !toolkit.getToolNames().contains("list-environment-instances")) {
            toolkit.registerTool(listEnvironmentInstances);
        }
        Set<String> localToolNames = new LinkedHashSet<>(toolkit.getToolNames());
        List<McpServerBinding> mcpBindings = resolveMcpBindings(def);
        registerMcpClients(toolkit, mcpBindings);
        registerSkillToolGroups(toolkit, def);
        Map<String, AgentTraceRuntime.ToolIdentity> identities = new LinkedHashMap<>();
        for (String toolName : localToolNames) {
            identities.put(toolName, new AgentTraceRuntime.ToolIdentity("LOCAL", null));
        }
        for (McpServerBinding binding : mcpBindings) {
            for (String toolName : binding.toolNames()) {
                identities.put(toolName,
                        new AgentTraceRuntime.ToolIdentity("MCP", binding.name()));
            }
        }
        if (runTraceMiddleware != null) {
            runTraceMiddleware.registerToolIdentities(def.getName(), identities);
        }
        return toolkit;
    }

    /**
     * 文件产物能力仅对 HARNESS Agent 自动开放：HARNESS 的沙箱里会产生任意文件，
     * 需要 artifact-upload-file / artifact-export-* 把文件上传到 TOS 并回传预签名链接。
     * 普通 REACT Agent 不自动注入，即使配置中误带 artifactExportTool 也会被过滤。
     * 上下文缺失（例如非对话渠道）时工具本身会拒绝，不会把文件错误归属给默认用户。
     */
    private List<String> effectiveTools(AgentDefinition def) {
        LinkedHashSet<String> names = new LinkedHashSet<>(def.getTools());
        if (def.getType() == AgentDefinition.Type.HARNESS
                && applicationContext.containsBean("artifactExportTool")) {
            names.add("artifactExportTool");
        } else {
            names.remove("artifactExportTool");
        }
        return List.copyOf(names);
    }

    /**
     * 注册 SkillToolGroup。
     *
     * <p>组内工具先按普通工具注册到 Toolkit，再归入对应的 SkillToolGroup；
     * 组默认 inactive，框架在加载 {@code activateOnSkill} 指定的技能后激活整组。
     *
     * <p>如果同一个工具也被 Agent 直接声明，这里不把它加入组：直接声明表示"始终可用"，
     * 不能让 Skill 激活状态反过来控制它。两条绑定的并集仍成立，只是显式直接绑定的优先级更高。
     */
    void registerSkillToolGroups(Toolkit toolkit, AgentDefinition def) {
        List<AgentTraceRuntime.SkillToolGroupBinding> traceBindings = new ArrayList<>();
        if (def.getToolGroups().isEmpty()) {
            if (runTraceMiddleware != null) {
                runTraceMiddleware.registerSkillToolGroups(def.getName(), traceBindings);
            }
            return;
        }
        if (def.getType() == AgentDefinition.Type.HARNESS) {
            /*
             * Harness 的工具选择发生在其自身运行时，AgentScope 的 SkillToolGroup 只在
             * REACT 的 load_skill 链路中激活。若这里仍创建 inactive group，成员虽然已注册进
             * Toolkit，却会从 Harness 模型 schema 中隐藏，表现为“日志显示有 19 个工具，
             * 模型实际只能看到 execute”。Harness 绑定工具组表示显式授予能力，因此保持成员
             * 为普通 active tool；工具组激活 skill 仍保留给 REACT 使用。
             */
            if (runTraceMiddleware != null) {
                runTraceMiddleware.registerSkillToolGroups(def.getName(), traceBindings);
            }
            log.info("[Agent] {} 为 HARNESS，工具组 {} 的成员直接生效，不创建 inactive SkillToolGroup",
                    def.getName(),
                    def.getToolGroups().stream().map(ToolGroupSpec::groupKey).toList());
            return;
        }
        Map<String, List<ToolMeta>> catalog = toolCatalog.groupedByBeanName();
        Set<String> directBeans = new HashSet<>(def.getDirectTools());
        for (ToolGroupSpec group : def.getToolGroups()) {
            if (notBlank(group.skillName())) {
                LinkedHashSet<String> runtimeToolNames = new LinkedHashSet<>();
                for (String beanName : group.toolBeanNames()) {
                    if (directBeans.contains(beanName)) {
                        continue;
                    }
                    for (ToolMeta meta : catalog.getOrDefault(beanName, List.of())) {
                        runtimeToolNames.add(meta.name());
                    }
                }
                if (runtimeToolNames.isEmpty()) {
                    log.warn("[Agent] {} 的工具组 {} 没有可动态激活的成员（成员可能全部被直接绑定覆盖）",
                            def.getName(), group.groupKey());
                    continue;
                }
                String description = notBlank(group.description())
                        ? group.description()
                        : group.displayName();
                toolkit.createSkillToolGroup(
                        group.groupKey(),
                        description,
                        false,
                        group.skillName());
                for (String toolName : runtimeToolNames) {
                    toolkit.addToolToGroup(group.groupKey(), toolName);
                }
                traceBindings.add(new AgentTraceRuntime.SkillToolGroupBinding(
                        group.groupKey(), group.skillName(), List.copyOf(runtimeToolNames)));
                log.info("[Agent] {} 注册 SkillToolGroup: group={}, skill={}, tools={}",
                        def.getName(), group.groupKey(), group.skillName(), runtimeToolNames);
            }
        }
        if (runTraceMiddleware != null) {
            runTraceMiddleware.registerSkillToolGroups(def.getName(), traceBindings);
        }
    }

    /**
     * 把 MCP 客户端注册进工具集，按<b>每个 MCP 自己的</b> enable / disable 名单过滤。
     *
     * <p>过滤发生在<b>注册期</b>：未入选的工具不会进 Toolkit，也就不进模型 schema，
     * 省的是 prompt token 而不只是可见性。两个名单都留空 = 注册该 MCP 的全部工具；
     * enable 非空时以它为准（框架侧 enable 覆盖 disable）。
     *
     * <p>名单的归属在改造后从 <b>agent</b> 下沉到 <b>MCP 服务端</b>（设计文档 D10）：
     * 同一个 MCP 被多个 agent 引用时只该有一份名单，否则会出现「同一 MCP 在不同 agent 里
     * 看到的工具不一样」这种在页面上无法解释的状态。名单随绑定一起传进来（见 {@link McpServerBinding}）。
     */
    static void registerMcpClients(Toolkit toolkit, List<McpServerBinding> bindings) {
        for (McpServerBinding binding : bindings) {
            if (binding.filtered()) {
                log.info("[MCP] {} 工具过滤: enable={} disable={}",
                        binding.name(), binding.enableTools(), binding.disableTools());
            }
            toolkit.registration()
                    .mcpClient(binding.client())
                    .enableTools(binding.enableTools())
                    .disableTools(binding.disableTools())
                    .apply();
        }
    }

    /** 是否显式提供 toolkit：声明了工具 bean 或 MCP 即算。 */
    private static boolean hasToolkit(AgentDefinition def) {
        return !def.getTools().isEmpty() || !def.getMcpNames().isEmpty();
    }

    /**
     * 解析 agent 声明的 MCP：建链并带上该 MCP 自己的工具名单。单个失败只告警跳过。
     *
     * <p>名单的归属只有一处：{@code md_mcp_server} 行（随绑定一起传进来，见 {@link McpServerBinding}）。
     * 历史上还有过「名单挂在 agent 定义上」的第二条路（Nacos / Local 源），已随 Nacos 数据源一起删除。
     */
    private List<McpServerBinding> resolveMcpBindings(AgentDefinition def) {
        List<String> mcpNames = def.getMcpNames();
        if (mcpNames == null || mcpNames.isEmpty()) {
            return List.of();
        }
        List<McpServerBinding> bindings = dbMcpClientFactory.resolveAll(mcpNames);
        if (bindings.size() < mcpNames.size()) {
            // resolveAll 对单个 MCP 只逐条 ERROR 后跳过，「少挂了」这件事必须在这里再说一次：
            // 工具少了只在模型行为上体现，页面与接口都看不出来（2026-09-24 的事故就是这样藏了两天）。
            log.warn("[Agent] {} 的 MCP 未全部挂载: 成功 {}/{}，缺失原因见上方的 [MCP] 行",
                    def.getName(), bindings.size(), mcpNames.size());
        }
        log.info("[Agent] {} 挂载 MCP: {} (成功 {} 个)", def.getName(), mcpNames, bindings.size());
        return bindings;
    }

    /**
     * 技能仓库的唯一装配路径：按 {@code skill-names} 从 MySQL 解析。
     *
     * <p>{@code skills}（本地目录）是历史字段，装配期忽略。REACT 只读 MySQL 技能库；
     * HARNESS 另外保留框架工作区技能源（沙箱 {@code /workspace/skills} 经 TOS 工作区配置持久化），
     * 同名时工作区技能优先于这里挂载的 MySQL 基线。
     *
     * <ul>
     *   <li>{@code skill-names} 非空 → 官方 MySQL 仓库外包一层名字白名单
     *       （见 {@link NamedSkillRepository}）；</li>
     *   <li>{@code skill-names} 为空 → 不挂技能仓库（不是挂一个空仓库，语义不同）。</li>
     * </ul>
     */
    private AgentSkillRepository resolveSkillRepository(AgentDefinition def) {
        return resolveSkillRepository(def, skillContentRepository);
    }

    /** 包可见重载：便于单测注入仓库，验证「本地目录存在也不会被读取」。 */
    AgentSkillRepository resolveSkillRepository(AgentDefinition def, AgentSkillRepository contentRepository) {
        List<String> skillNames = def.getSkillNames();
        if (skillNames == null || skillNames.isEmpty()) {
            if (notBlank(def.getSkills())) {
                log.warn("[Agent] {} 声明了历史技能目录 {}，但 skill-names 为空 —— "
                                + "技能只从 MySQL 按名加载，本 agent 不会挂载技能",
                        def.getName(), def.getSkills());
            }
            return null;
        }
        if (contentRepository == null) {
            throw new IllegalStateException("agent " + def.getName()
                    + " 声明了 skill-names，但 MySQL 技能仓库不可用");
        }
        // 关键：必须包一层名字白名单。框架会对传进来的仓库调 getAllSkills() 拼
        // <available_skills> 提示词段，直接把全库仓库交出去 = 每个 agent 都看到全部技能。
        log.info("[Agent] {} 挂载技能仓库（MySQL 按名收窄）: {}", def.getName(), skillNames);
        return new NamedSkillRepository(contentRepository, skillNames);
    }

    /**
     * 状态存储：库取配置、表取定义里冻结的 {@code state_table}。
     *
     * <p>三处刻意如此：
     *
     * <ol>
     *   <li><b>库名不再写死</b>。原来是字面量 {@code "md-agent-platform"}，于是 state 表和
     *       治理元数据挤在同一个 schema 里；两者体量与生命周期完全不同（state 是
     *       单行最大 1.65 MB 的大对象、可整体丢弃，元数据丢了平台就起不来），
     *       分开之后能各自定备份与保留策略。</li>
     *   <li><b>表名优先取 {@code state_table}</b>，为空才回落 agent 名 —— 存量行不必先刷数据，
     *       但新写入的一定带冻结值，改名才不会换表。</li>
     *   <li><b>表名要过白名单校验</b>。它现在是"页面可改的数据"，而框架会把它拼进
     *       SQL 的标识符位置（用反引号包裹）。反引号本身能被人为闭合，所以一个
     *       形如 {@code a`; DROP ...} 的表名就是一条注入路径 —— 校验放在装配期，
     *       让非法值在启动/重载时立刻暴露，而不是等某次对话去执行它。</li>
     * </ol>
     */
    private AgentStateStore resolveStateStore(AgentDefinition def) {
        return resolveStateStore(def, false);
    }

    private AgentStateStore resolveStateStore(AgentDefinition def, boolean required) {
        if (!notBlankStateStore(def.getStateStore()) && !required) {
            return null;
        }
        String table = notBlank(def.getStateTable()) ? def.getStateTable().trim() : def.getName();
        if (table == null || !STATE_TABLE_PATTERN.matcher(table).matches()) {
            throw new IllegalStateException(
                    "agent " + def.getName() + " 的 state_table 非法（只允许字母、数字、下划线、连字符，1-64 位）: " + table);
        }
        String database = platformProperties.getStateStoreDatabase();
        log.info("[Agent] {} 状态存储: MySQL {}.{}", def.getName(), database, table);
        return new MysqlAgentStateStore(dataSource, database, table, true);
    }

    /** state_store 列的判定：语义是"是否启用"，值是什么都不影响。 */
    private static boolean notBlankStateStore(String value) {
        return value != null && !value.isBlank();
    }

    // ==================== 工具方法 ====================

    private <T> T getBean(String name, Class<T> type) {
        try {
            return applicationContext.getBean(name, type);
        } catch (Exception e) {
            throw new IllegalStateException("Bean 不存在: " + name, e);
        }
    }

    /**
     * Trace 中间件由 build 流程无条件挂载，不能再从 Agent 的 middleware 列表重复挂载。
     * 历史配置可能仍保留这个 bean 名，因此这里静默跳过并告警，而不是让同一个
     * ModelCallEndEvent 经过两条 Trace 链。
     */
    private MiddlewareBase configuredMiddleware(String beanName) {
        /*
         * 旧组合 Middleware 已拆成四个固定组件，但存量 agent 配置仍可能保存旧 Bean 名。
         * 它不是用户可配置中间件，直接跳过，不能让一个历史引用阻断整个 AgentManager 启动。
         */
        if ("agentRunTraceMiddleware".equalsIgnoreCase(beanName)) {
            log.warn("[Agent] 忽略历史 Trace 中间件配置: {}", beanName);
            return null;
        }
        MiddlewareBase middleware = getBean(beanName, MiddlewareBase.class);
        if (middleware instanceof AgentLifecycleTraceMiddleware
                || middleware instanceof AgentReasoningTraceMiddleware
                || middleware instanceof AgentActingTraceMiddleware
                || middleware instanceof AgentControlEventTraceMiddleware) {
            log.warn("[Agent] 忽略重复配置的系统 Trace 中间件: {}", beanName);
            return null;
        }
        if (middleware == otelTracingMiddleware
                || middleware instanceof OtelTracingMiddleware) {
            log.warn("[Agent] 忽略重复配置的 OpenTelemetry 中间件: {}", beanName);
            return null;
        }
        return middleware;
    }

    private static boolean notBlank(String s) {
        return s != null && !s.isBlank();
    }

    /** 空名单归一为 null：框架把 null 与空列表都当作「不过滤」，显式归一到 null 便于日志区分。 */
    private static List<String> emptyToNull(List<String> list) {
        return (list == null || list.isEmpty()) ? null : list;
    }
}

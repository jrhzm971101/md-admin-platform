package com.md.agentplatform.server.controlplane;

import com.md.agentplatform.model.agent.entity.AgentEntity;
import com.md.agentplatform.model.agent.model.AgentDefinitionBundle;
import com.md.agentplatform.model.channel.entity.ChannelEntity;
import com.md.agentplatform.model.resource.entity.McpServerEntity;
import com.md.agentplatform.model.resource.entity.ModelEntity;
import com.md.agentplatform.model.resource.entity.PromptEntity;
import com.md.agentplatform.model.resource.entity.SkillMetaEntity;
import com.md.agentplatform.model.workflow.entity.WorkflowEntity;
import com.md.agentplatform.server.controlplane.store.ControlPlaneStore;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.stereotype.Component;

import java.time.Duration;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 控制面只读快照。
 *
 * <p>AgentManager 缓存的是可运行的 Agent 实例；本类缓存的是页面和装配共同依赖的数据库行束。
 * 两者职责不同：前者不能用 Redis 序列化，后者可以安全地在进程内复用。</p>
 *
 * <p>单实例时，本地快照的命中路径不需要任何数据库或 Redis 往返。多实例时可通过
 * {@code agent-platform.cache.redis-revision-enabled=true} 开启 Redis revision：
 * 任一实例写入后递增版本，其他实例在下一次读取时发现版本变化并重新加载。</p>
 */
@Component
public class ControlPlaneReadModel {

    private static final Logger log = LoggerFactory.getLogger(ControlPlaneReadModel.class);
    private static final String REVISION_KEY = "md-agent-platform:control-plane:revision";

    private final ControlPlaneStore store;

    @Autowired(required = false)
    private StringRedisTemplate redisTemplate;

    @Value("${agent-platform.cache.read-model-ttl-seconds:30}")
    private long ttlSeconds = 30;

    @Value("${agent-platform.cache.redis-revision-enabled:false}")
    private boolean redisRevisionEnabled;

    @Value("${agent-platform.cache.revision-check-ms:1000}")
    private long revisionCheckMs = 1000;

    private final Object lock = new Object();
    private volatile Snapshot snapshot;
    private volatile long nextRevisionCheckNanos;
    private volatile long lastRedisWarningNanos;

    public ControlPlaneReadModel(ControlPlaneStore store) {
        this.store = store;
    }

    public List<AgentDefinitionBundle> agentBundles() {
        return List.copyOf(current().agentBundles());
    }

    public AgentDefinitionBundle agentBundle(String name) {
        return name == null ? null : current().agentBundlesByName().get(name);
    }

    public List<AgentEntity> agents() {
        return List.copyOf(current().agents());
    }

    public AgentEntity agent(String name) {
        return name == null ? null : current().agentsByName().get(name);
    }

    public List<PromptEntity> prompts() {
        return List.copyOf(current().prompts());
    }

    public PromptEntity prompt(String key) {
        return key == null ? null : current().promptsByKey().get(key);
    }

    public List<McpServerEntity> mcpServers() {
        return List.copyOf(current().mcpServers());
    }

    public McpServerEntity mcpServer(String name) {
        return name == null ? null : current().mcpServersByName().get(name);
    }

    public List<SkillMetaEntity> skillMetas() {
        return List.copyOf(current().skillMetas());
    }

    public SkillMetaEntity skillMeta(String name) {
        return name == null ? null : current().skillMetasByName().get(name);
    }

    public List<ModelEntity> models() {
        return List.copyOf(current().models());
    }

    public ModelEntity model(String key) {
        return key == null ? null : current().modelsByKey().get(key);
    }

    public List<ChannelEntity> channels() {
        return List.copyOf(current().channels());
    }

    public ChannelEntity channel(String id) {
        return id == null ? null : current().channelsById().get(id);
    }

    public List<WorkflowEntity> workflows() {
        return List.copyOf(current().workflows());
    }

    public WorkflowEntity workflow(String key) {
        return key == null ? null : current().workflowsByKey().get(key);
    }

    /**
     * 让本地快照失效，并通知其他实例。调用点必须在数据库事务提交之后。
     */
    public void invalidate() {
        snapshot = null;
        nextRevisionCheckNanos = 0L;
        bumpSharedRevision();
    }

    /**
     * 强制从数据库重载。用于“重载全部 Agent”这类明确要求读取最新数据的运维动作。
     */
    public void refresh() {
        invalidate();
        current();
    }

    private Snapshot current() {
        Snapshot local = snapshot;
        if (local != null && !expired(local) && !sharedRevisionAdvanced(local)) {
            return local;
        }
        synchronized (lock) {
            local = snapshot;
            if (local != null && !expired(local) && !sharedRevisionAdvanced(local)) {
                return local;
            }
            Snapshot loaded = load();
            snapshot = loaded;
            return loaded;
        }
    }

    private boolean expired(Snapshot local) {
        if (ttlSeconds <= 0) {
            return false;
        }
        return System.nanoTime() - local.loadedAtNanos() >= Duration.ofSeconds(ttlSeconds).toNanos();
    }

    private boolean sharedRevisionAdvanced(Snapshot local) {
        if (!redisRevisionEnabled || redisTemplate == null) {
            return false;
        }
        long now = System.nanoTime();
        if (now < nextRevisionCheckNanos) {
            return false;
        }
        nextRevisionCheckNanos = now + Duration.ofMillis(Math.max(1, revisionCheckMs)).toNanos();
        Long remote = readSharedRevision();
        return remote != null && remote > local.sharedRevision();
    }

    private Snapshot load() {
        long sharedRevision = readSharedRevisionOrZero();
        List<AgentDefinitionBundle> bundles = store.loadAllAgentBundles();
        List<AgentEntity> agents = store.listAgents();
        List<PromptEntity> prompts = store.listPrompts();
        List<McpServerEntity> mcpServers = store.listMcpServers();
        List<SkillMetaEntity> skillMetas = store.listSkillMetas();
        List<ModelEntity> models = store.listModels();
        List<ChannelEntity> channels = store.listChannels();
        List<WorkflowEntity> workflows = store.listWorkflows();

        Snapshot loaded = new Snapshot(
                bundles,
                indexBundles(bundles),
                agents,
                index(agents, AgentEntity::getAgentName),
                prompts,
                index(prompts, PromptEntity::getPromptKey),
                mcpServers,
                index(mcpServers, McpServerEntity::getServerName),
                skillMetas,
                index(skillMetas, SkillMetaEntity::getSkillName),
                models,
                index(models, ModelEntity::getModelKey),
                channels,
                index(channels, ChannelEntity::getChannelId),
                workflows,
                index(workflows, WorkflowEntity::getWorkflowKey),
                sharedRevision,
                System.nanoTime());
        log.info("[ControlPlaneReadModel] 已加载快照: agents={}, prompts={}, skills={}, mcp={}, models={}, revision={}",
                bundles.size(), prompts.size(), skillMetas.size(), mcpServers.size(), models.size(), sharedRevision);
        return loaded;
    }

    private void bumpSharedRevision() {
        if (!redisRevisionEnabled || redisTemplate == null) {
            return;
        }
        try {
            redisTemplate.opsForValue().increment(REVISION_KEY);
        } catch (RuntimeException e) {
            warnRedis("递增控制面 revision 失败，多实例失效将退化为 TTL", e);
        }
    }

    private long readSharedRevisionOrZero() {
        Long revision = readSharedRevision();
        return revision == null ? 0L : revision;
    }

    private Long readSharedRevision() {
        if (!redisRevisionEnabled || redisTemplate == null) {
            return null;
        }
        try {
            String raw = redisTemplate.opsForValue().get(REVISION_KEY);
            return raw == null ? 0L : Long.parseLong(raw);
        } catch (RuntimeException e) {
            warnRedis("读取控制面 revision 失败，继续使用本地快照/TTL", e);
            return null;
        }
    }

    private void warnRedis(String message, RuntimeException error) {
        long now = System.nanoTime();
        if (lastRedisWarningNanos == 0
                || now - lastRedisWarningNanos >= Duration.ofSeconds(30).toNanos()) {
            lastRedisWarningNanos = now;
            log.warn("[ControlPlaneReadModel] {}: {}", message, error.toString());
        }
    }

    private static Map<String, AgentDefinitionBundle> indexBundles(
            List<AgentDefinitionBundle> bundles) {
        Map<String, AgentDefinitionBundle> indexed = new LinkedHashMap<>();
        for (AgentDefinitionBundle bundle : bundles) {
            if (bundle != null && bundle.getAgent() != null) {
                indexed.put(bundle.getAgent().getAgentName(), bundle);
            }
        }
        return Map.copyOf(indexed);
    }

    private static <T> Map<String, T> index(List<T> rows, java.util.function.Function<T, String> key) {
        Map<String, T> indexed = new LinkedHashMap<>();
        for (T row : rows) {
            if (row != null) {
                String value = key.apply(row);
                if (value != null) {
                    indexed.put(value, row);
                }
            }
        }
        return Map.copyOf(indexed);
    }

    private record Snapshot(
            List<AgentDefinitionBundle> agentBundles,
            Map<String, AgentDefinitionBundle> agentBundlesByName,
            List<AgentEntity> agents,
            Map<String, AgentEntity> agentsByName,
            List<PromptEntity> prompts,
            Map<String, PromptEntity> promptsByKey,
            List<McpServerEntity> mcpServers,
            Map<String, McpServerEntity> mcpServersByName,
            List<SkillMetaEntity> skillMetas,
            Map<String, SkillMetaEntity> skillMetasByName,
            List<ModelEntity> models,
            Map<String, ModelEntity> modelsByKey,
            List<ChannelEntity> channels,
            Map<String, ChannelEntity> channelsById,
            List<WorkflowEntity> workflows,
            Map<String, WorkflowEntity> workflowsByKey,
            long sharedRevision,
            long loadedAtNanos) {

        private Snapshot {
            agentBundles = List.copyOf(agentBundles);
            agents = List.copyOf(agents);
            prompts = List.copyOf(prompts);
            mcpServers = List.copyOf(mcpServers);
            skillMetas = List.copyOf(skillMetas);
            models = List.copyOf(models);
            channels = List.copyOf(channels);
            workflows = List.copyOf(workflows);
        }
    }
}

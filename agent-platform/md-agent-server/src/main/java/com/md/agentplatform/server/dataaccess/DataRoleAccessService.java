package com.md.agentplatform.server.dataaccess;

import com.md.agentplatform.model.dataaccess.model.DataRoleResourceType;

import com.md.agentplatform.model.agent.model.AgentDefinition;
import com.md.agentplatform.server.agent.AgentDefinitionResolver;
import com.md.agentplatform.server.agent.ToolCatalog;
import com.md.agentplatform.server.schedule.store.ScheduleMapper;
import com.md.agentplatform.model.agent.model.ToolMeta;
import com.md.agentplatform.server.controlplane.store.ControlPlaneStore;
import com.md.agentplatform.model.agent.entity.AgentEntity;
import com.md.agentplatform.model.channel.entity.ChannelEntity;
import com.md.agentplatform.model.dataaccess.entity.DataRoleResourceEntity;
import com.md.agentplatform.model.resource.entity.McpServerEntity;
import com.md.agentplatform.model.resource.entity.ModelEntity;
import com.md.agentplatform.model.resource.entity.PromptEntity;
import com.md.agentplatform.model.resource.entity.SkillMetaEntity;
import com.md.agentplatform.model.toolgroup.entity.ToolGroupEntity;
import com.md.agentplatform.model.workflow.entity.WorkflowEntity;
import com.md.agentplatform.server.controlplane.store.mapper.DataRoleResourceMapper;
import com.md.agentplatform.server.controlplane.store.mapper.ToolGroupMapper;
import com.md.agentplatform.model.toolgroup.model.ToolGroupSpec;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.stereotype.Service;

import java.util.Collection;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * 平台操作权限 + 数据角色资源范围的统一判定。
 *
 * <p>平台角色解决“能不能执行某类操作”，来自 IAM JWT 的
 * {@code platform_permissions.agent}；数据角色解决“能操作哪些资源”，来自 Agent 本地
 * {@code md_role_user + md_role_permission}。资源创建人默认拥有自己创建的资源；
 * Tool / Middleware 没有创建人，只能由数据角色显式授权。
 */
@Service
public class DataRoleAccessService {

    private static final String PLATFORM = "agent";

    private final boolean securityEnabled;
    private final DataRoleResourceMapper resourceMapper;
    private final ControlPlaneStore controlPlaneStore;
    private final ToolGroupMapper toolGroupMapper;
    private final ScheduleMapper scheduleMapper;
    private final ToolCatalog toolCatalog;
    private final AgentDefinitionResolver definitionResolver;

    public DataRoleAccessService(
            @Value("${md.security.enabled:false}") boolean securityEnabled,
            DataRoleResourceMapper resourceMapper,
            ControlPlaneStore controlPlaneStore,
            ToolGroupMapper toolGroupMapper,
            ScheduleMapper scheduleMapper,
            ToolCatalog toolCatalog,
            AgentDefinitionResolver definitionResolver) {
        this.securityEnabled = securityEnabled;
        this.resourceMapper = resourceMapper;
        this.controlPlaneStore = controlPlaneStore;
        this.toolGroupMapper = toolGroupMapper;
        this.scheduleMapper = scheduleMapper;
        this.toolCatalog = toolCatalog;
        this.definitionResolver = definitionResolver;
    }

    public boolean isSecurityEnabled() {
        return securityEnabled;
    }

    public boolean isSuperAdmin(Jwt jwt) {
        return !securityEnabled || jwt != null && "SUPER_ADMIN".equals(jwt.getClaimAsString("role"));
    }

    public String userId(Jwt jwt, String fallback) {
        if (!securityEnabled) {
            return fallback == null || fallback.isBlank() ? "console" : fallback;
        }
        return jwt == null ? null : jwt.getSubject();
    }

    /**
     * 审计与业务归属使用的操作者名称。
     *
     * <p>安全开启时只认 JWT 的 preferred_username；数字 subject 仍只用于数据角色绑定，
     * 不写进 run / session / created_by 这些需要人读的字段。
     */
    public String actor(Jwt jwt, String fallback) {
        if (!securityEnabled) {
            return fallback == null || fallback.isBlank() ? "console" : fallback.trim();
        }
        if (jwt == null) {
            return fallback == null || fallback.isBlank() ? null : fallback.trim();
        }
        String preferred = jwt.getClaimAsString("preferred_username");
        return preferred == null || preferred.isBlank() ? jwt.getSubject() : preferred.trim();
    }

    /** 已由 ActorHeaderWebFilter 从 JWT 覆盖过的操作者头。 */
    public String actor(String operator, String fallback) {
        if (operator != null && !operator.isBlank()) {
            return operator.trim();
        }
        return fallback == null || fallback.isBlank() ? "console" : fallback.trim();
    }

    public AccessSnapshot snapshot(Jwt jwt) {
        if (isSuperAdmin(jwt)) {
            return AccessSnapshot.superAdminSnapshot();
        }
        String userId = userId(jwt, null);
        String username = username(jwt);
        if (userId == null || !userId.matches("\\d+")) {
            return new AccessSnapshot(false, null, username, Set.of());
        }
        Set<String> granted = new LinkedHashSet<>();
        for (DataRoleResourceEntity row : resourceMapper.findGrantedToUser(Long.parseLong(userId))) {
            granted.add(key(row.getResourceType(), row.getResourceKey()));
        }
        return new AccessSnapshot(false, userId, username, granted);
    }

    public boolean hasPermission(Jwt jwt, String permission) {
        if (!securityEnabled || isSuperAdmin(jwt)) {
            return true;
        }
        if (jwt == null) {
            return false;
        }
        Object platforms = jwt.getClaims().get("platform_permissions");
        if (!(platforms instanceof Map<?, ?> map)) {
            return false;
        }
        Object values = map.get(PLATFORM);
        return values instanceof Collection<?> collection
                && collection.stream().map(String::valueOf).anyMatch(permission::equals);
    }

    public void requirePermission(Jwt jwt, String permission) {
        if (!hasPermission(jwt, permission)) {
            throw ResourceAuthorizationException.permission(permission);
        }
    }

    public void requireAnyPermission(Jwt jwt, String... permissions) {
        for (String permission : permissions) {
            if (hasPermission(jwt, permission)) {
                return;
            }
        }
        throw ResourceAuthorizationException.permission(String.join(" | ", permissions));
    }

    public boolean canAccess(
            AccessSnapshot access,
            DataRoleResourceType type,
            String key,
            String ownerId) {
        if (access.superAdmin()) {
            return true;
        }
        if (key == null || key.isBlank()) {
            return true;
        }
        if (access.username() != null && access.username().equals(ownerId)) {
            return true;
        }
        return access.granted().contains(key(type, key));
    }

    /** 当前用户按资源类型显式授予的 key；superAdmin 返回 null 表示无需过滤。 */
    public Set<String> grantedKeys(AccessSnapshot access, DataRoleResourceType type) {
        if (access == null || access.superAdmin()) {
            return null;
        }
        String prefix = type.name() + ":";
        return access.granted().stream()
                .filter(value -> value.startsWith(prefix))
                .map(value -> value.substring(prefix.length()))
                .collect(java.util.stream.Collectors.toUnmodifiableSet());
    }

    public String username(AccessSnapshot access) {
        return access == null ? null : access.username();
    }

    public boolean canAccess(
            Jwt jwt,
            DataRoleResourceType type,
            String key,
            String ownerId) {
        return canAccess(snapshot(jwt), type, key, ownerId);
    }

    public void requireResource(
            AccessSnapshot access,
            DataRoleResourceType type,
            String key,
            String ownerId) {
        if (!canAccess(access, type, key, ownerId)) {
            throw ResourceAuthorizationException.resource(type, key);
        }
    }

    /** 注解式资源授权的统一入口：自动解析资源创建人。 */
    public void requireResourceAccess(
            Jwt jwt,
            DataRoleResourceType type,
            String key) {
        requireResource(snapshot(jwt), type, key, ownerOf(type, key));
    }

    public String ownerOf(DataRoleResourceType type, String key) {
        if (key == null || key.isBlank()) {
            return null;
        }
        return switch (type) {
            case AGENT -> owner(controlPlaneStore.findAgent(key));
            case PROMPT -> owner(controlPlaneStore.findPrompt(key));
            case SKILL -> owner(controlPlaneStore.findSkillMeta(key));
            case MCP -> owner(controlPlaneStore.findMcpServer(key));
            case MODEL -> owner(controlPlaneStore.findModel(key));
            case WORKFLOW -> owner(controlPlaneStore.findWorkflow(key));
            case CHANNEL -> owner(controlPlaneStore.findChannel(key));
            case TOOL_GROUP -> {
                ToolGroupEntity group = toolGroupMapper.selectById(key);
                yield group == null ? null : group.getCreatedBy();
            }
            case SCHEDULE -> {
                var schedule = scheduleMapper.selectById(key);
                yield schedule == null ? null : schedule.getCreatedBy();
            }
            case TOOL, MIDDLEWARE, ENVIRONMENT -> null;
        };
    }

    /**
     * Agent 调用的完整资源校验：Agent 本身 + Prompt + 模型 + 工具 + ToolGroup +
     * Skill + MCP + Middleware + 环境 + 子 Agent。
     */
    public void requireAgentInvocation(Jwt jwt, String agentName) {
        requirePermission(jwt, "agent:use");
        if (!securityEnabled) {
            return;
        }
        AgentDefinition definition = definitionResolver.resolve(agentName);
        if (definition == null) {
            throw new IllegalArgumentException("Agent 不存在或未装配: " + agentName);
        }
        AccessSnapshot access = snapshot(jwt);
        requireDefinitionResources(access, definition, new LinkedHashSet<>());
    }

    private void requireDefinitionResources(
            AccessSnapshot access,
            AgentDefinition definition,
            Set<String> visitedAgents) {
        if (definition == null || !visitedAgents.add(definition.getName())) {
            return;
        }
        requireResource(access, DataRoleResourceType.AGENT, definition.getName(),
                ownerOf(DataRoleResourceType.AGENT, definition.getName()));
        requireResource(access, DataRoleResourceType.PROMPT, definition.getPromptKey(),
                ownerOf(DataRoleResourceType.PROMPT, definition.getPromptKey()));
        requireResource(access, DataRoleResourceType.MODEL, definition.getModelRef(),
                ownerOf(DataRoleResourceType.MODEL, definition.getModelRef()));
        requireResource(access, DataRoleResourceType.MODEL, definition.getFallbackModelRef(),
                ownerOf(DataRoleResourceType.MODEL, definition.getFallbackModelRef()));
        for (String skill : definition.getSkillNames()) {
            requireResource(access, DataRoleResourceType.SKILL, skill,
                    ownerOf(DataRoleResourceType.SKILL, skill));
        }
        for (String mcp : definition.getMcpNames()) {
            requireResource(access, DataRoleResourceType.MCP, mcp,
                    ownerOf(DataRoleResourceType.MCP, mcp));
        }
        for (String middleware : definition.getMiddleware()) {
            requireResource(access, DataRoleResourceType.MIDDLEWARE, middleware, null);
        }
        requireResource(access, DataRoleResourceType.ENVIRONMENT, definition.getEnvironment(), null);

        Map<String, List<ToolMeta>> byBean = toolCatalog.groupedByBeanName();
        for (String beanName : definition.getDirectTools()) {
            for (ToolMeta tool : byBean.getOrDefault(beanName, List.of())) {
                requireResource(access, DataRoleResourceType.TOOL, tool.name(), null);
            }
        }
        for (ToolGroupSpec group : definition.getToolGroups()) {
            requireResource(access, DataRoleResourceType.TOOL_GROUP, group.groupKey(),
                    ownerOf(DataRoleResourceType.TOOL_GROUP, group.groupKey()));
            for (String beanName : group.toolBeanNames()) {
                for (ToolMeta tool : byBean.getOrDefault(beanName, List.of())) {
                    requireResource(access, DataRoleResourceType.TOOL, tool.name(), null);
                }
            }
        }
        for (String subAgent : definition.getSubAgents()) {
            requireDefinitionResources(access, definitionResolver.resolve(subAgent), visitedAgents);
        }
    }

    public List<String> missingAgentResources(Jwt jwt, String agentName) {
        AgentDefinition definition = definitionResolver.resolve(agentName);
        if (definition == null) {
            return List.of("AGENT/" + agentName);
        }
        AccessSnapshot access = snapshot(jwt);
        Set<String> missing = new LinkedHashSet<>();
        collectMissing(access, definition, new LinkedHashSet<>(), missing);
        return List.copyOf(missing);
    }

    private void collectMissing(
            AccessSnapshot access,
            AgentDefinition definition,
            Set<String> visited,
            Set<String> missing) {
        if (definition == null || !visited.add(definition.getName())) {
            return;
        }
        check(access, DataRoleResourceType.AGENT, definition.getName(), missing);
        check(access, DataRoleResourceType.PROMPT, definition.getPromptKey(), missing);
        check(access, DataRoleResourceType.MODEL, definition.getModelRef(), missing);
        definition.getSkillNames().forEach(key -> check(access, DataRoleResourceType.SKILL, key, missing));
        definition.getMcpNames().forEach(key -> check(access, DataRoleResourceType.MCP, key, missing));
        definition.getMiddleware().forEach(key -> check(access, DataRoleResourceType.MIDDLEWARE, key, missing));
        check(access, DataRoleResourceType.ENVIRONMENT, definition.getEnvironment(), missing);
        Map<String, List<ToolMeta>> byBean = toolCatalog.groupedByBeanName();
        for (String beanName : definition.getDirectTools()) {
            for (ToolMeta tool : byBean.getOrDefault(beanName, List.of())) {
                check(access, DataRoleResourceType.TOOL, tool.name(), missing);
            }
        }
        for (ToolGroupSpec group : definition.getToolGroups()) {
            check(access, DataRoleResourceType.TOOL_GROUP, group.groupKey(), missing);
            for (String beanName : group.toolBeanNames()) {
                for (ToolMeta tool : byBean.getOrDefault(beanName, List.of())) {
                    check(access, DataRoleResourceType.TOOL, tool.name(), missing);
                }
            }
        }
        for (String subAgent : definition.getSubAgents()) {
            collectMissing(access, definitionResolver.resolve(subAgent), visited, missing);
        }
    }

    private void check(
            AccessSnapshot access,
            DataRoleResourceType type,
            String key,
            Set<String> missing) {
        if (key != null && !key.isBlank() && !canAccess(access, type, key, ownerOf(type, key))) {
            missing.add(type.name() + "/" + key);
        }
    }

    private static String owner(Object row) {
        return switch (row) {
            case AgentEntity value -> value.getCreatedBy();
            case PromptEntity value -> value.getCreatedBy();
            case SkillMetaEntity value -> value.getCreatedBy();
            case McpServerEntity value -> value.getCreatedBy();
            case ModelEntity value -> value.getCreatedBy();
            case WorkflowEntity value -> value.getCreatedBy();
            case ChannelEntity value -> value.getCreatedBy();
            case null, default -> null;
        };
    }

    private static String key(String type, String key) {
        return type + '\u0000' + key;
    }

    private static String key(DataRoleResourceType type, String key) {
        return key(type.name(), key);
    }

    public record AccessSnapshot(
            boolean superAdmin,
            String userId,
            String username,
            Set<String> granted) {

        public AccessSnapshot {
            granted = Set.copyOf(granted);
        }

        private static AccessSnapshot superAdminSnapshot() {
            return new AccessSnapshot(true, null, null, Set.of());
        }
    }

    private static String username(Jwt jwt) {
        return jwt == null ? null : jwt.getClaimAsString("preferred_username");
    }
}

package com.md.agentplatform.server.dataaccess;

import com.md.agentplatform.model.dataaccess.request.DataRoleUpsertRequest;
import com.md.agentplatform.model.dataaccess.model.DataRoleResourceType;
import com.md.agentplatform.model.dataaccess.response.DataRoleViews;
import com.md.agentplatform.model.common.response.PageResult;
import com.md.agentplatform.server.common.PageQuery;

import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import com.md.agentplatform.server.agent.ToolCatalog;
import com.md.agentplatform.model.agent.model.ToolMeta;
import com.md.agentplatform.server.controlplane.ControlPlaneReadModel;
import com.md.agentplatform.model.common.exception.ControlPlaneValidationException;
import com.md.agentplatform.model.agent.entity.AgentEntity;
import com.md.agentplatform.model.channel.entity.ChannelEntity;
import com.md.agentplatform.model.dataaccess.entity.DataRoleEntity;
import com.md.agentplatform.model.dataaccess.entity.DataRoleResourceEntity;
import com.md.agentplatform.model.dataaccess.entity.DataRoleUserEntity;
import com.md.agentplatform.model.resource.entity.McpServerEntity;
import com.md.agentplatform.model.resource.entity.ModelEntity;
import com.md.agentplatform.model.resource.entity.PromptEntity;
import com.md.agentplatform.model.resource.entity.SkillMetaEntity;
import com.md.agentplatform.model.schedule.entity.AgentScheduleEntity;
import com.md.agentplatform.model.toolgroup.entity.ToolGroupEntity;
import com.md.agentplatform.model.workflow.entity.WorkflowEntity;
import com.md.agentplatform.server.controlplane.MiddlewareCatalog;
import com.md.agentplatform.server.environment.EnvironmentAdminService;
import com.md.agentplatform.server.schedule.store.ScheduleMapper;
import com.md.agentplatform.model.environment.response.EnvironmentViews;
import com.md.agentplatform.server.controlplane.store.mapper.DataRoleMapper;
import com.md.agentplatform.server.controlplane.store.mapper.DataRoleResourceMapper;
import com.md.agentplatform.server.controlplane.store.mapper.DataRoleUserMapper;
import com.md.agentplatform.server.controlplane.store.mapper.ToolGroupMapper;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;

/** Agent 本地数据角色及其资源访问关系。 */
@Service
public class DataRoleAdminService {

    private static final Pattern ROLE_KEY = Pattern.compile("[A-Za-z0-9_-]{1,128}");
    private static final String ACTOR_DEFAULT = "console";

    private final DataRoleMapper roleMapper;
    private final DataRoleResourceMapper resourceMapper;
    private final DataRoleUserMapper userMapper;
    private final DataRoleAccessService accessService;
    private final ControlPlaneReadModel readModel;
    private final ToolCatalog toolCatalog;
    private final MiddlewareCatalog middlewareCatalog;
    private final ToolGroupMapper toolGroupMapper;
    private final EnvironmentAdminService environmentAdminService;
    private final ScheduleMapper scheduleMapper;

    public DataRoleAdminService(
            DataRoleMapper roleMapper,
            DataRoleResourceMapper resourceMapper,
            DataRoleUserMapper userMapper,
            DataRoleAccessService accessService,
            ControlPlaneReadModel readModel,
            ToolCatalog toolCatalog,
            MiddlewareCatalog middlewareCatalog,
            ToolGroupMapper toolGroupMapper,
            EnvironmentAdminService environmentAdminService,
            ScheduleMapper scheduleMapper) {
        this.roleMapper = roleMapper;
        this.resourceMapper = resourceMapper;
        this.userMapper = userMapper;
        this.accessService = accessService;
        this.readModel = readModel;
        this.toolCatalog = toolCatalog;
        this.middlewareCatalog = middlewareCatalog;
        this.toolGroupMapper = toolGroupMapper;
        this.environmentAdminService = environmentAdminService;
        this.scheduleMapper = scheduleMapper;
    }

    public List<DataRoleViews.RoleView> list() {
        List<DataRoleEntity> roles = roleMapper.selectList(
                Wrappers.<DataRoleEntity>lambdaQuery()
                        .orderByDesc(DataRoleEntity::getUpdatedAtMs)
                        .orderByAsc(DataRoleEntity::getRoleKey));
        return toViews(roles);
    }

    public PageResult<DataRoleViews.RoleView> listPage(
            String keyword, int page, int size) {
        PageQuery pageQuery = PageQuery.of(page, size);
        var query = Wrappers.<DataRoleEntity>lambdaQuery()
                .and(keyword != null && !keyword.isBlank(), wrapper -> wrapper
                        .like(DataRoleEntity::getRoleKey, keyword.trim())
                        .or().like(DataRoleEntity::getDisplayName, keyword.trim())
                        .or().like(DataRoleEntity::getDescription, keyword.trim()));
        long total = roleMapper.selectCount(query);
        List<DataRoleEntity> roles = roleMapper.selectList(query
                .orderByDesc(DataRoleEntity::getUpdatedAtMs)
                .orderByAsc(DataRoleEntity::getRoleKey)
                .last("LIMIT " + pageQuery.size() + " OFFSET " + pageQuery.offset()));
        return PageResult.of(
                toViews(roles), total, pageQuery.page(), pageQuery.size());
    }

    private List<DataRoleViews.RoleView> toViews(List<DataRoleEntity> roles) {
        if (roles.isEmpty()) {
            return List.of();
        }
        Set<String> keys = new LinkedHashSet<>();
        for (DataRoleEntity role : roles) {
            keys.add(role.getRoleKey());
        }
        Map<String, List<DataRoleViews.ResourceRef>> resources = resourcesByRole(keys);
        Map<String, List<Long>> users = usersByRole(keys);
        List<DataRoleViews.RoleView> result = new ArrayList<>(roles.size());
        for (DataRoleEntity role : roles) {
            result.add(toView(
                    role,
                    resources.getOrDefault(role.getRoleKey(), List.of()),
                    users.getOrDefault(role.getRoleKey(), List.of())));
        }
        return result;
    }

    public DataRoleViews.RoleView find(String roleKey) {
        String key = normalizeRoleKey(roleKey);
        if (key == null) {
            return null;
        }
        DataRoleEntity role = roleMapper.selectById(key);
        return role == null ? null : toView(role, resourcesOf(key), usersOf(key));
    }

    public List<DataRoleViews.ResourceOption> resourceOptions(String operator) {
        String actor = actor(operator);
        List<DataRoleViews.ResourceOption> result = new ArrayList<>();
        for (AgentEntity agent : readModel.agents()) {
            result.add(databaseOption(DataRoleResourceType.AGENT, agent.getAgentName(),
                    agent.getDisplayName(), agent.getDescription(),
                    Boolean.FALSE.equals(agent.getEnabled()) ? "DISABLED" : agent.getStatus(),
                    agent.getCreatedBy(), actor));
        }
        for (PromptEntity prompt : readModel.prompts()) {
            result.add(databaseOption(DataRoleResourceType.PROMPT, prompt.getPromptKey(),
                    prompt.getDisplayName(), prompt.getDescription(), prompt.getStatus(),
                    prompt.getCreatedBy(), actor));
        }
        for (SkillMetaEntity skill : readModel.skillMetas()) {
            result.add(databaseOption(DataRoleResourceType.SKILL, skill.getSkillName(),
                    skill.getDisplayName(), skill.getDescription(), skill.getStatus(),
                    skill.getCreatedBy(), actor));
        }
        for (McpServerEntity mcp : readModel.mcpServers()) {
            result.add(databaseOption(DataRoleResourceType.MCP, mcp.getServerName(),
                    mcp.getDisplayName(), mcp.getDescription(), mcp.getStatus(),
                    mcp.getCreatedBy(), actor));
        }
        for (ToolMeta tool : toolCatalog.list()) {
            result.add(codeOption(DataRoleResourceType.TOOL, tool.name(),
                    tool.name(), tool.description(), "AVAILABLE"));
        }
        for (MiddlewareCatalog.MiddlewareMeta middleware : middlewareCatalog.list()) {
            result.add(codeOption(DataRoleResourceType.MIDDLEWARE, middleware.beanName(),
                    middleware.simpleName(), middleware.className(), "AVAILABLE"));
        }
        for (ModelEntity model : readModel.models()) {
            result.add(databaseOption(DataRoleResourceType.MODEL, model.getModelKey(),
                    model.getDisplayName(), model.getPurpose(), model.getStatus(),
                    model.getCreatedBy(), actor));
        }
        for (WorkflowEntity workflow : readModel.workflows()) {
            result.add(databaseOption(DataRoleResourceType.WORKFLOW, workflow.getWorkflowKey(),
                    workflow.getDisplayName(), workflow.getDescription(), workflow.getStatus(),
                    workflow.getCreatedBy(), actor));
        }
        for (ChannelEntity channel : readModel.channels()) {
            result.add(databaseOption(DataRoleResourceType.CHANNEL, channel.getChannelId(),
                    channel.getDisplayName(), channel.getDescription(), channel.getStatus(),
                    channel.getCreatedBy(), actor));
        }
        for (ToolGroupEntity group : toolGroupMapper.selectList(
                Wrappers.<ToolGroupEntity>lambdaQuery().orderByAsc(ToolGroupEntity::getGroupKey))) {
            result.add(databaseOption(DataRoleResourceType.TOOL_GROUP, group.getGroupKey(),
                    group.getDisplayName(), group.getDescription(),
                    Boolean.FALSE.equals(group.getEnabled()) ? "DISABLED" : "AVAILABLE",
                    group.getCreatedBy(), actor));
        }
        for (EnvironmentViews.EnvironmentRow environment : environmentAdminService.list()) {
            result.add(databaseOption(DataRoleResourceType.ENVIRONMENT, environment.envCode(),
                    environment.displayName(), environment.description(),
                    environment.enabled() ? "AVAILABLE" : "DISABLED",
                    null, actor));
        }
        for (AgentScheduleEntity schedule : scheduleMapper.selectList(null)) {
            result.add(databaseOption(DataRoleResourceType.SCHEDULE, schedule.getScheduleKey(),
                    schedule.getDisplayName(), schedule.getDescription(),
                    schedule.getState(), schedule.getCreatedBy(), actor));
        }
        return result;
    }

    @Transactional
    public boolean create(DataRoleUpsertRequest input, String operator) {
        Normalized normalized = normalize(input, null);
        if (roleMapper.selectById(normalized.roleKey()) != null) {
            return false;
        }
        long now = System.currentTimeMillis();
        String actor = actor(operator);
        DataRoleEntity entity = new DataRoleEntity();
        entity.setRoleKey(normalized.roleKey());
        entity.setDisplayName(normalized.displayName());
        entity.setDescription(normalized.description());
        entity.setEnabled(normalized.enabled());
        entity.setCreatedAtMs(now);
        entity.setUpdatedAtMs(now);
        entity.setCreatedBy(actor);
        entity.setUpdatedBy(actor);
        roleMapper.insert(entity);
        replaceResources(entity.getRoleKey(), normalized.resources());
        replaceUsers(entity.getRoleKey(), normalized.userIds(), actor);
        invalidateAccessAfterCommit();
        return true;
    }

    @Transactional
    public boolean update(String roleKey, DataRoleUpsertRequest input, String operator) {
        String key = normalizeRoleKey(roleKey);
        DataRoleEntity entity = key == null ? null : roleMapper.selectById(key);
        if (entity == null) {
            return false;
        }
        Normalized normalized = normalize(input, key);
        entity.setDisplayName(normalized.displayName());
        entity.setDescription(normalized.description());
        entity.setEnabled(normalized.enabled());
        entity.setUpdatedAtMs(System.currentTimeMillis());
        entity.setUpdatedBy(actor(operator));
        roleMapper.updateById(entity);
        replaceResources(key, normalized.resources());
        replaceUsers(key, normalized.userIds(), actor(operator));
        invalidateAccessAfterCommit();
        return true;
    }

    @Transactional
    public void delete(String roleKey) {
        String key = normalizeRoleKey(roleKey);
        if (key == null || roleMapper.selectById(key) == null) {
            throw new ControlPlaneValidationException("数据角色不存在: " + roleKey);
        }
        resourceMapper.deleteByRoleKey(key);
        userMapper.deleteByRoleKey(key);
        roleMapper.deleteById(key);
        invalidateAccessAfterCommit();
    }

    private Normalized normalize(DataRoleUpsertRequest input, String authoritativeKey) {
        if (input == null) {
            throw new ControlPlaneValidationException("数据角色请求体不能为空");
        }
        List<String> problems = new ArrayList<>();
        String roleKey = authoritativeKey == null ? normalizeRoleKey(input.roleKey()) : authoritativeKey;
        if (roleKey == null) {
            problems.add("role-key 不能为空，且只允许字母、数字、下划线、连字符");
        }
        String displayName = trim(input.displayName());
        if (displayName == null) {
            problems.add("角色名称不能为空");
        }
        List<DataRoleViews.ResourceRef> resources = normalizeResources(input.resources(), problems);
        if (resources.isEmpty() && problems.isEmpty()) {
            problems.add("数据角色至少绑定一个资源");
        }
        if (!problems.isEmpty()) {
            throw new ControlPlaneValidationException(problems);
        }
        return new Normalized(
                roleKey,
                displayName,
                trim(input.description()),
                input.enabled() == null || input.enabled(),
                resources,
                normalizeUserIds(input.userIds()));
    }

    private void invalidateAccessAfterCommit() {
        if (TransactionSynchronizationManager.isSynchronizationActive()) {
            TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
                @Override
                public void afterCommit() {
                    accessService.invalidateAccessCache();
                }
            });
            return;
        }
        accessService.invalidateAccessCache();
    }

    private List<DataRoleViews.ResourceRef> normalizeResources(
            List<DataRoleViews.ResourceRef> input,
            List<String> problems) {
        Map<String, Set<String>> available = new LinkedHashMap<>();
        for (DataRoleResourceType type : DataRoleResourceType.values()) {
            available.put(type.name(), new LinkedHashSet<>());
        }
        for (DataRoleViews.ResourceOption option : resourceOptions(null)) {
            available.get(option.resourceType().name()).add(option.resourceKey());
        }

        Set<String> seen = new LinkedHashSet<>();
        List<DataRoleViews.ResourceRef> result = new ArrayList<>();
        for (DataRoleViews.ResourceRef resource : input == null ? List.<DataRoleViews.ResourceRef>of() : input) {
            if (resource == null) {
                continue;
            }
            DataRoleResourceType type = resource.resourceType();
            String key = trim(resource.resourceKey());
            if (type == null) {
                problems.add("resource-type 只能是 AGENT、PROMPT 或 TOOL");
                continue;
            }
            if (key == null) {
                problems.add("resource-key 不能为空");
                continue;
            }
            if (!seen.add(type.name() + '\u0000' + key)) {
                continue;
            }
            if (!available.get(type.name()).contains(key)) {
                problems.add("资源不存在: " + type + "/" + key);
                continue;
            }
            result.add(new DataRoleViews.ResourceRef(type, key));
        }
        return List.copyOf(result);
    }

    private void replaceResources(String roleKey, List<DataRoleViews.ResourceRef> resources) {
        resourceMapper.deleteByRoleKey(roleKey);
        for (DataRoleViews.ResourceRef resource : resources) {
            DataRoleResourceEntity row = new DataRoleResourceEntity();
            row.setRoleKey(roleKey);
            row.setResourceType(resource.resourceType().name());
            row.setResourceKey(resource.resourceKey());
            resourceMapper.insert(row);
        }
    }

    private List<DataRoleViews.ResourceRef> resourcesOf(String roleKey) {
        return resourceMapper.findByRoleKey(roleKey).stream()
                .map(row -> new DataRoleViews.ResourceRef(
                        DataRoleResourceType.valueOf(row.getResourceType()),
                        row.getResourceKey()))
                .toList();
    }

    private Map<String, List<DataRoleViews.ResourceRef>> resourcesByRole(Collection<String> roleKeys) {
        Map<String, List<DataRoleViews.ResourceRef>> grouped = new LinkedHashMap<>();
        for (DataRoleResourceEntity row : resourceMapper.findByRoleKeys(roleKeys)) {
            grouped.computeIfAbsent(row.getRoleKey(), ignored -> new ArrayList<>())
                    .add(new DataRoleViews.ResourceRef(
                            DataRoleResourceType.valueOf(row.getResourceType()),
                            row.getResourceKey()));
        }
        return grouped;
    }

    private List<Long> usersOf(String roleKey) {
        return userMapper.findByRoleKey(roleKey).stream()
                .map(DataRoleUserEntity::getUserId)
                .toList();
    }

    private Map<String, List<Long>> usersByRole(Collection<String> roleKeys) {
        Map<String, List<Long>> grouped = new LinkedHashMap<>();
        for (DataRoleUserEntity row : userMapper.findByRoleKeys(roleKeys)) {
            grouped.computeIfAbsent(row.getRoleKey(), ignored -> new ArrayList<>())
                    .add(row.getUserId());
        }
        return grouped;
    }

    private void replaceUsers(String roleKey, List<Long> userIds, String actor) {
        userMapper.deleteByRoleKey(roleKey);
        long now = System.currentTimeMillis();
        for (Long userId : userIds) {
            DataRoleUserEntity binding = new DataRoleUserEntity();
            binding.setRoleKey(roleKey);
            binding.setUserId(userId);
            binding.setCreatedAtMs(now);
            binding.setCreatedBy(actor);
            userMapper.insert(binding);
        }
    }

    private static DataRoleViews.RoleView toView(
            DataRoleEntity entity,
            List<DataRoleViews.ResourceRef> resources,
            List<Long> userIds) {
        return new DataRoleViews.RoleView(
                entity.getRoleKey(),
                entity.getDisplayName(),
                entity.getDescription(),
                Boolean.TRUE.equals(entity.getEnabled()),
                List.copyOf(resources),
                List.copyOf(userIds),
                entity.getCreatedAtMs() == null ? 0 : entity.getCreatedAtMs(),
                entity.getUpdatedAtMs() == null ? 0 : entity.getUpdatedAtMs(),
                entity.getCreatedBy(),
                entity.getUpdatedBy());
    }

    private static String normalizeRoleKey(String raw) {
        String value = trim(raw);
        return value != null && ROLE_KEY.matcher(value).matches() ? value : null;
    }

    private static String trim(String raw) {
        return raw == null || raw.isBlank() ? null : raw.trim();
    }

    private static String actor(String raw) {
        return raw == null || raw.isBlank() ? ACTOR_DEFAULT : raw.trim();
    }

    private static List<Long> normalizeUserIds(List<Long> raw) {
        if (raw == null || raw.isEmpty()) {
            return List.of();
        }
        return raw.stream()
                .filter(java.util.Objects::nonNull)
                .filter(id -> id > 0)
                .distinct()
                .toList();
    }

    private static DataRoleViews.ResourceOption databaseOption(
            DataRoleResourceType type,
            String key,
            String displayName,
            String description,
            String status,
            String ownerId,
            String actor) {
        boolean defaultVisible = ownerId != null && ownerId.equals(actor);
        return new DataRoleViews.ResourceOption(
                type,
                key,
                displayName == null || displayName.isBlank() ? key : displayName,
                description,
                status,
                ownerId,
                defaultVisible,
                "DATABASE");
    }

    private static DataRoleViews.ResourceOption codeOption(
            DataRoleResourceType type,
            String key,
            String displayName,
            String description,
            String status) {
        return new DataRoleViews.ResourceOption(
                type,
                key,
                displayName,
                description,
                status,
                null,
                false,
                "CODE_SCAN");
    }

    private record Normalized(
            String roleKey,
            String displayName,
            String description,
            boolean enabled,
            List<DataRoleViews.ResourceRef> resources,
            List<Long> userIds) {
    }
}

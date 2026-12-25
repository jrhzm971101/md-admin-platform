package com.md.agentplatform.server.controlplane.store;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import com.md.agentplatform.model.agent.entity.AgentEntity;
import com.md.agentplatform.model.agent.entity.AgentMemoryEntity;
import com.md.agentplatform.model.agent.entity.AgentRefEntity;
import com.md.agentplatform.model.agent.entity.AgentRuntimeEntity;
import com.md.agentplatform.model.agent.entity.AgentSubAgentEntity;
import com.md.agentplatform.model.agent.entity.AgentToolGroupEntity;
import com.md.agentplatform.model.agent.entity.AgentWorkspaceEntity;
import com.md.agentplatform.model.agent.model.AgentDefinitionBundle;
import com.md.agentplatform.model.common.exception.ControlPlaneValidationException;
import com.md.agentplatform.model.resource.entity.ResourceVersionEntity;
import com.md.agentplatform.server.controlplane.store.mapper.AgentMapper;
import com.md.agentplatform.server.controlplane.store.mapper.AgentMemoryMapper;
import com.md.agentplatform.server.controlplane.store.mapper.AgentRefMapper;
import com.md.agentplatform.server.controlplane.store.mapper.AgentRuntimeMapper;
import com.md.agentplatform.server.controlplane.store.mapper.AgentSubAgentMapper;
import com.md.agentplatform.server.controlplane.store.mapper.AgentToolGroupMapper;
import com.md.agentplatform.server.controlplane.store.mapper.AgentWorkspaceMapper;
import com.md.agentplatform.server.controlplane.store.mapper.ResourceVersionMapper;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.function.Function;

/** Agent 七表聚合的读取、整体替换与删除。 */
final class AgentControlPlaneStore {

    private static final Logger log = LoggerFactory.getLogger(AgentControlPlaneStore.class);

    private final AgentMapper agentMapper;
    private final AgentRefMapper refMapper;
    private final AgentRuntimeMapper runtimeMapper;
    private final AgentMemoryMapper memoryMapper;
    private final AgentWorkspaceMapper workspaceMapper;
    private final AgentSubAgentMapper subAgentMapper;
    private final AgentToolGroupMapper agentToolGroupMapper;
    private final ResourceVersionMapper versionMapper;
    private final ControlPlanePayloadValidator validator;

    AgentControlPlaneStore(
            AgentMapper agentMapper,
            AgentRefMapper refMapper,
            AgentRuntimeMapper runtimeMapper,
            AgentMemoryMapper memoryMapper,
            AgentWorkspaceMapper workspaceMapper,
            AgentSubAgentMapper subAgentMapper,
            AgentToolGroupMapper agentToolGroupMapper,
            ResourceVersionMapper versionMapper,
            ControlPlanePayloadValidator validator) {
        this.agentMapper = agentMapper;
        this.refMapper = refMapper;
        this.runtimeMapper = runtimeMapper;
        this.memoryMapper = memoryMapper;
        this.workspaceMapper = workspaceMapper;
        this.subAgentMapper = subAgentMapper;
        this.agentToolGroupMapper = agentToolGroupMapper;
        this.versionMapper = versionMapper;
        this.validator = validator;
    }

    List<AgentEntity> list() {
        return agentMapper.selectList(Wrappers.<AgentEntity>lambdaQuery()
                .orderByDesc(AgentEntity::getUpdatedAtMs)
                .orderByAsc(AgentEntity::getAgentName));
    }

    AgentEntity find(String agentName) {
        return isBlank(agentName) ? null : agentMapper.selectById(agentName);
    }

    AgentDefinitionBundle loadBundle(String agentName) {
        if (isBlank(agentName)) return null;
        AgentEntity agent = agentMapper.selectById(agentName);
        if (agent == null) return null;
        AgentDefinitionBundle bundle = new AgentDefinitionBundle();
        bundle.setAgent(agent);
        bundle.setRef(refMapper.selectById(agentName));
        bundle.setRuntime(runtimeMapper.selectById(agentName));
        bundle.setMemory(memoryMapper.selectById(agentName));
        bundle.setWorkspace(workspaceMapper.selectById(agentName));
        bundle.setSubAgents(loadSubAgents(agentName));
        bundle.setToolGroupKeys(loadToolGroupKeys(agentName));
        return bundle;
    }

    List<AgentDefinitionBundle> loadAllBundles() {
        List<AgentEntity> agents = agentMapper.selectList(Wrappers.<AgentEntity>lambdaQuery()
                .orderByAsc(AgentEntity::getAgentName));
        Map<String, AgentRefEntity> refs =
                index(refMapper.selectList(null), AgentRefEntity::getAgentName);
        Map<String, AgentRuntimeEntity> runtimes =
                index(runtimeMapper.selectList(null), AgentRuntimeEntity::getAgentName);
        Map<String, AgentMemoryEntity> memories =
                index(memoryMapper.selectList(null), AgentMemoryEntity::getAgentName);
        Map<String, AgentWorkspaceEntity> workspaces =
                index(workspaceMapper.selectList(null), AgentWorkspaceEntity::getAgentName);
        Map<String, List<AgentSubAgentEntity>> subAgents = groupSubAgents(
                subAgentMapper.selectList(Wrappers.<AgentSubAgentEntity>lambdaQuery()
                        .orderByAsc(AgentSubAgentEntity::getAgentName)
                        .orderByAsc(AgentSubAgentEntity::getSortOrder)));
        Map<String, List<String>> toolGroups = groupToolGroupKeys(
                agentToolGroupMapper.selectList(Wrappers.<AgentToolGroupEntity>lambdaQuery()
                        .orderByAsc(AgentToolGroupEntity::getAgentName)
                        .orderByAsc(AgentToolGroupEntity::getSortOrder)
                        .orderByAsc(AgentToolGroupEntity::getGroupKey)));

        List<AgentDefinitionBundle> bundles = new ArrayList<>(agents.size());
        for (AgentEntity agent : agents) {
            String name = agent.getAgentName();
            AgentDefinitionBundle bundle = new AgentDefinitionBundle();
            bundle.setAgent(agent);
            bundle.setRef(refs.get(name));
            bundle.setRuntime(runtimes.get(name));
            bundle.setMemory(memories.get(name));
            bundle.setWorkspace(workspaces.get(name));
            bundle.setSubAgents(subAgents.getOrDefault(name, List.of()));
            bundle.setToolGroupKeys(toolGroups.getOrDefault(name, List.of()));
            bundles.add(bundle);
        }
        log.debug("控制面加载 agent 定义束: {} 个", bundles.size());
        return bundles;
    }

    boolean create(AgentDefinitionBundle bundle, String operator) {
        validator.validateAgentContent(bundle);
        AgentEntity incoming = bundle.getAgent();
        if (agentMapper.selectById(incoming.getAgentName()) != null) return false;
        incoming.initGovernance(operator, System.currentTimeMillis());
        if (incoming.getEnabled() == null) incoming.setEnabled(Boolean.TRUE);
        replaceRows(bundle);
        log.info("控制面新建 agent: {} type={} operator={}",
                incoming.getAgentName(), incoming.getAgentType(), operator);
        return true;
    }

    boolean save(AgentDefinitionBundle bundle, String operator) {
        AgentEntity incoming = bundle == null ? null : bundle.getAgent();
        if (incoming == null || isBlank(incoming.getAgentName())) {
            throw new ControlPlaneValidationException("agent-name 不能为空");
        }
        AgentEntity existing = agentMapper.selectById(incoming.getAgentName());
        if (existing == null) return false;
        String existingType = normalizeType(existing.getAgentType());
        String incomingType = normalizeType(incoming.getAgentType());
        validateAgentTypeTransition(existingType, incomingType, bundle);
        if (incomingType == null || incomingType.equals(existingType)) {
            incoming.setAgentType(existingType);
        }
        validator.validateAgentContent(bundle);
        incoming.advanceDraft(existing, operator, System.currentTimeMillis());
        if (incoming.getEnabled() == null) incoming.setEnabled(existing.getEnabled());
        replaceRows(bundle);
        log.info("控制面保存 agent 草稿: {} → v{} status={} operator={}",
                incoming.getAgentName(), incoming.getVersion(), incoming.getStatus(), operator);
        return true;
    }

    void delete(String agentName) {
        if (isBlank(agentName)) return;
        subAgentMapper.deleteByAgentName(agentName);
        agentToolGroupMapper.delete(Wrappers.<AgentToolGroupEntity>lambdaQuery()
                .eq(AgentToolGroupEntity::getAgentName, agentName));
        workspaceMapper.deleteById(agentName);
        memoryMapper.deleteById(agentName);
        runtimeMapper.deleteById(agentName);
        refMapper.deleteById(agentName);
        agentMapper.deleteById(agentName);
        int snapshots = versionMapper.delete(Wrappers.<ResourceVersionEntity>lambdaQuery()
                .eq(ResourceVersionEntity::getResourceType, ResourceType.AGENT.name())
                .eq(ResourceVersionEntity::getResourceName, agentName));
        log.info("控制面删除 agent: {}（7 张表 + {} 份版本快照）", agentName, snapshots);
    }

    void replaceRows(AgentDefinitionBundle bundle) {
        String agentName = bundle.agentName();
        replaceRow(agentName, bundle.getAgent(), agentMapper);
        replaceRow(agentName, bundle.getRef(), refMapper);
        replaceRow(agentName, bundle.getRuntime(), runtimeMapper);
        replaceRow(agentName, bundle.getMemory(), memoryMapper);
        replaceRow(agentName, bundle.getWorkspace(), workspaceMapper);
        replaceSubAgents(agentName, bundle.getSubAgents());
        replaceToolGroups(agentName, bundle.getToolGroupKeys());
    }

    static void validateAgentTypeTransition(
            String existingType,
            String incomingType,
            AgentDefinitionBundle bundle) {
        if (incomingType == null || incomingType.equals(existingType)) return;
        if ("REACT".equals(existingType) && "HARNESS".equals(incomingType)) {
            if (bundle == null
                    || bundle.getWorkspace() == null
                    || isBlank(bundle.getWorkspace().getWorkspacePath())) {
                throw new ControlPlaneValidationException(
                        "REACT 升级为 HARNESS 必须提供 workspace 配置");
            }
            return;
        }
        throw new ControlPlaneValidationException("agent 类型不可从 " + existingType
                + " 变更为 " + incomingType + "；仅支持 REACT → HARNESS 升级");
    }

    private List<AgentSubAgentEntity> loadSubAgents(String agentName) {
        return subAgentMapper.selectList(Wrappers.<AgentSubAgentEntity>lambdaQuery()
                .eq(AgentSubAgentEntity::getAgentName, agentName)
                .orderByAsc(AgentSubAgentEntity::getSortOrder));
    }

    private List<String> loadToolGroupKeys(String agentName) {
        return agentToolGroupMapper.selectList(Wrappers.<AgentToolGroupEntity>lambdaQuery()
                        .eq(AgentToolGroupEntity::getAgentName, agentName)
                        .orderByAsc(AgentToolGroupEntity::getSortOrder)
                        .orderByAsc(AgentToolGroupEntity::getGroupKey))
                .stream()
                .map(AgentToolGroupEntity::getGroupKey)
                .toList();
    }

    private <T> void replaceRow(String agentName, T row, BaseMapper<T> mapper) {
        mapper.deleteById(agentName);
        if (row != null) mapper.insert(row);
    }

    private void replaceSubAgents(String agentName, List<AgentSubAgentEntity> subAgents) {
        subAgentMapper.deleteByAgentName(agentName);
        if (subAgents == null || subAgents.isEmpty()) return;
        int order = 0;
        for (AgentSubAgentEntity sub : subAgents) {
            sub.setId(null);
            sub.setAgentName(agentName);
            if (sub.getSortOrder() == null) sub.setSortOrder(order);
            subAgentMapper.insert(sub);
            order++;
        }
    }

    private void replaceToolGroups(String agentName, List<String> groupKeys) {
        agentToolGroupMapper.delete(Wrappers.<AgentToolGroupEntity>lambdaQuery()
                .eq(AgentToolGroupEntity::getAgentName, agentName));
        if (groupKeys == null || groupKeys.isEmpty()) return;
        int order = 0;
        for (String groupKey : groupKeys) {
            AgentToolGroupEntity binding = new AgentToolGroupEntity();
            binding.setAgentName(agentName);
            binding.setGroupKey(groupKey);
            binding.setSortOrder(order++);
            agentToolGroupMapper.insert(binding);
        }
    }

    private static <T> Map<String, T> index(List<T> rows, Function<T, String> keyFn) {
        Map<String, T> indexed = new HashMap<>(Math.max(16, rows.size() * 2));
        for (T row : rows) indexed.put(keyFn.apply(row), row);
        return indexed;
    }

    private static Map<String, List<AgentSubAgentEntity>> groupSubAgents(
            List<AgentSubAgentEntity> rows) {
        Map<String, List<AgentSubAgentEntity>> grouped = new LinkedHashMap<>();
        for (AgentSubAgentEntity row : rows) {
            grouped.computeIfAbsent(row.getAgentName(), key -> new ArrayList<>(4)).add(row);
        }
        return grouped;
    }

    private static Map<String, List<String>> groupToolGroupKeys(
            List<AgentToolGroupEntity> rows) {
        Map<String, List<String>> grouped = new LinkedHashMap<>();
        for (AgentToolGroupEntity row : rows) {
            grouped.computeIfAbsent(row.getAgentName(), ignored -> new ArrayList<>(4))
                    .add(row.getGroupKey());
        }
        return grouped;
    }

    private static String normalizeType(String raw) {
        return raw == null ? null : raw.trim().toUpperCase(Locale.ROOT);
    }

    private static boolean isBlank(String value) {
        return value == null || value.isBlank();
    }
}

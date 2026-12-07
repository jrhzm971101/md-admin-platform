package com.md.agentplatform.server.agent;

import com.md.agentplatform.model.agent.model.ToolMeta;
import com.md.agentplatform.model.agent.response.AgentRowView;
import com.md.agentplatform.model.common.response.PageResult;

import com.md.agentplatform.server.controlplane.ControlPlanePublishService;
import com.md.agentplatform.server.controlplane.ControlPlaneValidator;
import com.md.agentplatform.model.agent.model.AgentDefinitionBundle;
import com.md.agentplatform.server.controlplane.store.ControlPlaneStore;
import com.md.agentplatform.server.controlplane.store.ResourceType;
import com.md.agentplatform.model.resource.response.ResourceVersionInfo;
import com.md.agentplatform.model.agent.entity.AgentEntity;
import com.md.agentplatform.server.dataaccess.DataRoleAccessService;
import com.md.agentplatform.server.common.PageQuery;
import com.md.agentplatform.server.controlplane.store.mapper.AgentMapper;
import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import com.md.agentplatform.model.dataaccess.model.DataRoleResourceType;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.stereotype.Service;
import reactor.core.publisher.Mono;
import reactor.core.scheduler.Schedulers;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.function.Supplier;
import java.util.Set;

/** Agent 管理用例实现：集中处理校验、授权过滤、引用保护和运行时编排。 */
@Service
public class AgentAdminServiceImpl implements AgentAdminService {

    private final ControlPlaneStore store;
    private final ControlPlaneValidator validator;
    private final ControlPlanePublishService publishService;
    private final AgentManager agentManager;
    private final DataRoleAccessService authorization;
    private final AgentMapper agentMapper;

    public AgentAdminServiceImpl(
            ControlPlaneStore store,
            ControlPlaneValidator validator,
            ControlPlanePublishService publishService,
            AgentManager agentManager,
            DataRoleAccessService authorization,
            AgentMapper agentMapper) {
        this.store = store;
        this.validator = validator;
        this.publishService = publishService;
        this.agentManager = agentManager;
        this.authorization = authorization;
        this.agentMapper = agentMapper;
    }

    @Override
    public Mono<List<AgentRowView>> list(Jwt jwt) {
        return blocking(() -> {
            DataRoleAccessService.AccessSnapshot access = authorization.snapshot(jwt);
            List<AgentRowView> rows = new ArrayList<>();
            for (AgentDefinitionBundle bundle : store.loadAllAgentBundles()) {
                AgentEntity agent = bundle.getAgent();
                if (authorization.canAccess(
                        access,
                        DataRoleResourceType.AGENT,
                        bundle.agentName(),
                        agent == null ? null : agent.getCreatedBy())) {
                    rows.add(AgentRowView.from(bundle, agentManager.exists(bundle.agentName())));
                }
            }
            return rows;
        });
    }

    @Override
    public Mono<PageResult<AgentRowView>> listPage(
            Jwt jwt, String keyword, String agentType, String status,
            String category, int page, int size) {
        return blocking(() -> {
            PageQuery pageQuery = PageQuery.of(page, size);
            DataRoleAccessService.AccessSnapshot access = authorization.snapshot(jwt);
            var query = Wrappers.<AgentEntity>lambdaQuery()
                    .eq(agentType != null && !agentType.isBlank(),
                            AgentEntity::getAgentType, agentType)
                    .eq(status != null && !status.isBlank(),
                            AgentEntity::getStatus, status)
                    .eq(category != null && !category.isBlank(),
                            AgentEntity::getCategory, category)
                    .and(keyword != null && !keyword.isBlank(), wrapper -> wrapper
                            .like(AgentEntity::getAgentName, keyword.trim())
                            .or().like(AgentEntity::getDisplayName, keyword.trim())
                            .or().like(AgentEntity::getDescription, keyword.trim()));
            applyAccess(query, access);
            long total = agentMapper.selectCount(query);
            List<AgentEntity> entities = agentMapper.selectList(query
                    .orderByDesc(AgentEntity::getUpdatedAtMs)
                    .orderByAsc(AgentEntity::getAgentName)
                    .last("LIMIT " + pageQuery.size() + " OFFSET " + pageQuery.offset()));
            List<AgentRowView> rows = entities.stream()
                    .map(agent -> store.loadAgentBundle(agent.getAgentName()))
                    .filter(bundle -> bundle != null && bundle.getAgent() != null)
                    .map(bundle -> AgentRowView.from(
                            bundle, agentManager.exists(bundle.agentName())))
                    .toList();
            return PageResult.of(rows, total, pageQuery.page(), pageQuery.size());
        });
    }

    @Override
    public Mono<List<ToolMeta>> availableTools(Jwt jwt) {
        return blocking(() -> {
            DataRoleAccessService.AccessSnapshot access = authorization.snapshot(jwt);
            return agentManager.listAvailableTools().stream()
                    .filter(tool -> authorization.canAccess(
                            access, DataRoleResourceType.TOOL, tool.name(), null))
                    .toList();
        });
    }

    @Override
    public Mono<AgentDefinitionBundle> detail(String name) {
        return blocking(() -> {
            AgentDefinitionBundle bundle = store.loadAgentBundle(name);
            if (bundle == null) {
                throw AgentAdminException.notFound(name);
            }
            return bundle;
        });
    }

    @Override
    public Mono<List<ResourceVersionInfo>> versions(String name) {
        return blocking(() -> store.listVersions(ResourceType.AGENT, name));
    }

    @Override
    public Mono<AgentDefinitionBundle> create(AgentDefinitionBundle body, String operator) {
        return blocking(() -> {
            validator.validate(body);
            if (!store.createAgent(body, operator(operator))) {
                throw AgentAdminException.conflict(
                        "agent 已存在: " + body.agentName(),
                        Map.of());
            }
            return body;
        });
    }

    @Override
    public Mono<AgentDefinitionBundle> save(String name, AgentDefinitionBundle body, String operator) {
        return blocking(() -> {
            if (body.getAgent() == null) {
                body.setAgent(new AgentEntity());
            }
            body.getAgent().setAgentName(name);
            forceOwnerName(body, name);
            validator.validate(body);
            if (!store.saveAgent(body, operator(operator))) {
                throw AgentAdminException.notFound(name);
            }
            return body;
        });
    }

    @Override
    public Mono<Void> delete(String name) {
        return blocking(() -> {
            requireExisting(name);
            List<String> referencingAgents = store.findReferencingAgents(ResourceType.AGENT, name);
            if (!referencingAgents.isEmpty()) {
                throw AgentAdminException.conflict(
                        "被 " + referencingAgents.size() + " 个父 agent 当作子 agent 引用，不能删除",
                        Map.of("referencingAgents", referencingAgents));
            }
            List<String> referencingWorkflows = store.findReferencingWorkflows(name);
            if (!referencingWorkflows.isEmpty()) {
                throw AgentAdminException.conflict(
                        "被 " + referencingWorkflows.size() + " 个已发布的工作流引用，不能删除",
                        Map.of("referencingWorkflows", referencingWorkflows));
            }
            store.deleteAgent(name);
            agentManager.unregister(name);
            return null;
        });
    }

    @Override
    public Mono<ControlPlanePublishService.PublishResult> publish(
            String name, String operator, String changeNote) {
        return blocking(() -> {
            requireExisting(name);
            return publishService.publish(ResourceType.AGENT, name, operator(operator), changeNote);
        });
    }

    @Override
    public Mono<ControlPlanePublishService.PublishResult> rollback(
            String name, int version, String operator) {
        return blocking(() -> {
            requireExisting(name);
            return publishService.rollback(ResourceType.AGENT, name, version, operator(operator));
        });
    }

    @Override
    public Mono<String> reload(String name) {
        return blocking(() -> agentManager.reload(name).getName());
    }

    @Override
    public Mono<Integer> reloadAll() {
        return blocking(agentManager::reloadAll);
    }

    private void requireExisting(String name) {
        if (store.findAgent(name) == null) {
            throw AgentAdminException.notFound(name);
        }
    }

    /** 从属表都以 agent_name 为整体替换键，统一对齐路径名，避免主从记录错位。 */
    private static void forceOwnerName(AgentDefinitionBundle bundle, String name) {
        if (bundle.getRef() != null) {
            bundle.getRef().setAgentName(name);
        }
        if (bundle.getRuntime() != null) {
            bundle.getRuntime().setAgentName(name);
        }
        if (bundle.getMemory() != null) {
            bundle.getMemory().setAgentName(name);
        }
        if (bundle.getWorkspace() != null) {
            bundle.getWorkspace().setAgentName(name);
        }
        if (bundle.getSubAgents() != null) {
            bundle.getSubAgents().forEach(sub -> sub.setAgentName(name));
        }
    }

    private static <T> Mono<T> blocking(Supplier<T> work) {
        return Mono.fromCallable(work::get).subscribeOn(Schedulers.boundedElastic());
    }

    private static String operator(String raw) {
        return raw == null || raw.isBlank() ? "console" : raw.trim();
    }

    private void applyAccess(
            com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper<AgentEntity> query,
            DataRoleAccessService.AccessSnapshot access) {
        if (access.superAdmin()) {
            return;
        }
        Set<String> granted = authorization.grantedKeys(
                access, DataRoleResourceType.AGENT);
        String username = authorization.username(access);
        if ((username == null || username.isBlank()) && (granted == null || granted.isEmpty())) {
            query.apply("1 = 0");
            return;
        }
        query.and(wrapper -> {
            if (username != null && !username.isBlank()) {
                wrapper.eq(AgentEntity::getCreatedBy, username);
            }
            if (granted != null && !granted.isEmpty()) {
                if (username != null && !username.isBlank()) {
                    wrapper.or();
                }
                wrapper.in(AgentEntity::getAgentName, granted);
            }
        });
    }
}

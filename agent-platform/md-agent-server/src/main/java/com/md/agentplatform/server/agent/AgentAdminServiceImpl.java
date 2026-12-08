package com.md.agentplatform.server.agent;

import com.md.agentplatform.model.agent.model.ToolMeta;
import com.md.agentplatform.model.agent.response.AgentOptionView;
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
import com.md.agentplatform.model.dataaccess.model.DataRoleResourceType;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.stereotype.Service;
import reactor.core.publisher.Mono;
import reactor.core.scheduler.Schedulers;

import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.function.Supplier;

/** Agent 管理用例实现：集中处理校验、授权过滤、引用保护和运行时编排。 */
@Service
public class AgentAdminServiceImpl implements AgentAdminService {

    private final ControlPlaneStore store;
    private final ControlPlaneValidator validator;
    private final ControlPlanePublishService publishService;
    private final AgentManager agentManager;
    private final DataRoleAccessService authorization;

    public AgentAdminServiceImpl(
            ControlPlaneStore store,
            ControlPlaneValidator validator,
            ControlPlanePublishService publishService,
            AgentManager agentManager,
            DataRoleAccessService authorization) {
        this.store = store;
        this.validator = validator;
        this.publishService = publishService;
        this.agentManager = agentManager;
        this.authorization = authorization;
    }

    @Override
    public Mono<List<AgentRowView>> list(Jwt jwt) {
        return blocking(() -> {
            DataRoleAccessService.AccessSnapshot access = authorization.snapshot(jwt);
            return store.loadAllAgentBundles().stream()
                    .filter(bundle -> canAccess(access, bundle))
                    .map(bundle -> AgentRowView.from(
                            bundle, agentManager.exists(bundle.agentName())))
                    .toList();
        });
    }

    @Override
    public Mono<List<AgentOptionView>> listOptions(Jwt jwt) {
        return blocking(() -> {
            DataRoleAccessService.AccessSnapshot access = authorization.snapshot(jwt);
            return store.listAgents().stream()
                    .filter(agent -> authorization.canAccess(
                            access,
                            DataRoleResourceType.AGENT,
                            agent.getAgentName(),
                            agent.getCreatedBy()))
                    .map(agent -> new AgentOptionView(
                            agent.getAgentName(),
                            blankToName(agent.getDisplayName(), agent.getAgentName()),
                            agent.getAgentType(),
                            agent.getDescription(),
                            agentManager.exists(agent.getAgentName())))
                    .toList();
        });
    }

    @Override
    public Mono<PageResult<AgentRowView>> listPage(
            Jwt jwt, String keyword, String agentType, String status,
            String category, int page, int size) {
        return blocking(() -> {
            PageQuery pageQuery = PageQuery.of(page, size);
            DataRoleAccessService.AccessSnapshot access = authorization.snapshot(jwt);
            List<AgentDefinitionBundle> matching = store.loadAllAgentBundles().stream()
                    .filter(bundle -> canAccess(access, bundle))
                    .filter(bundle -> matches(bundle.getAgent(), keyword, agentType, status, category))
                    .sorted(Comparator
                            .comparingLong((AgentDefinitionBundle bundle) -> {
                                Long updatedAt = bundle.getAgent().getUpdatedAtMs();
                                return updatedAt == null ? 0L : updatedAt;
                            })
                            .reversed()
                            .thenComparing(
                                    bundle -> bundle.getAgent().getAgentName(),
                                    Comparator.nullsLast(String::compareTo)))
                    .toList();
            int from = Math.min(pageQuery.offset(), matching.size());
            int to = Math.min(from + pageQuery.size(), matching.size());
            List<AgentRowView> rows = matching.subList(from, to).stream()
                    .map(bundle -> AgentRowView.from(
                            bundle, agentManager.exists(bundle.agentName())))
                    .toList();
            return PageResult.of(rows, matching.size(), pageQuery.page(), pageQuery.size());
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

    private boolean canAccess(
            DataRoleAccessService.AccessSnapshot access,
            AgentDefinitionBundle bundle) {
        AgentEntity agent = bundle == null ? null : bundle.getAgent();
        return agent != null && authorization.canAccess(
                access,
                DataRoleResourceType.AGENT,
                agent.getAgentName(),
                agent.getCreatedBy());
    }

    private static boolean matches(
            AgentEntity agent,
            String keyword,
            String agentType,
            String status,
            String category) {
        if (agent == null) {
            return false;
        }
        if (agentType != null && !agentType.isBlank()
                && !agentType.equals(agent.getAgentType())) {
            return false;
        }
        if (status != null && !status.isBlank()
                && !status.equals(agent.getStatus())) {
            return false;
        }
        if (category != null && !category.isBlank()
                && !category.equals(agent.getCategory())) {
            return false;
        }
        if (keyword == null || keyword.isBlank()) {
            return true;
        }
        String needle = keyword.trim().toLowerCase(Locale.ROOT);
        return contains(agent.getAgentName(), needle)
                || contains(agent.getDisplayName(), needle)
                || contains(agent.getDescription(), needle);
    }

    private static boolean contains(String value, String needle) {
        return value != null && value.toLowerCase(Locale.ROOT).contains(needle);
    }

    private static String blankToName(String value, String fallback) {
        return value == null || value.isBlank() ? fallback : value;
    }
}

package com.md.agentplatform.server.agent;

import com.md.agentplatform.server.controlplane.store.AgentDefinitionBundle;
import com.md.agentplatform.server.controlplane.store.entity.AgentEntity;
import com.md.agentplatform.server.controlplane.store.entity.AgentRefEntity;
import com.md.agentplatform.server.controlplane.store.entity.AgentSubAgentEntity;

import java.util.List;

/**
 * Agent 列表行：主表字段 + 引用名清单 + 运行时是否已注册。
 *
 * <p>投影逻辑属于服务层，不放在 Controller 中。
 */
public record AgentRowView(
        String agentName,
        String displayName,
        String agentType,
        String description,
        String category,
        List<String> bizTags,
        String status,
        Integer version,
        Integer publishedVersion,
        Long publishedAtMs,
        Boolean enabled,
        Long updatedAtMs,
        String promptKey,
        List<String> tools,
        List<String> toolGroupKeys,
        List<String> middleware,
        List<String> skillNames,
        List<String> mcpNames,
        List<String> subAgentNames,
        boolean loaded) {

    public static AgentRowView from(AgentDefinitionBundle bundle, boolean loaded) {
        AgentEntity agent = bundle.getAgent();
        AgentRefEntity ref = bundle.getRef();
        return new AgentRowView(
                agent.getAgentName(),
                agent.getDisplayName(),
                agent.getAgentType(),
                agent.getDescription(),
                agent.getCategory(),
                agent.getBizTags(),
                agent.getStatus(),
                agent.getVersion(),
                agent.getPublishedVersion(),
                agent.getPublishedAtMs(),
                agent.getEnabled(),
                agent.getUpdatedAtMs(),
                blankToNull(ref == null ? null : ref.getPromptKey()),
                shrink(ref == null ? null : ref.getTools()),
                shrink(bundle.getToolGroupKeys()),
                shrink(ref == null ? null : ref.getMiddleware()),
                shrink(ref == null ? null : ref.getSkillNames()),
                shrink(ref == null ? null : ref.getMcpNames()),
                bundle.getSubAgents() == null
                        ? List.of()
                        : bundle.getSubAgents().stream()
                                .map(AgentSubAgentEntity::getSubName)
                                .toList(),
                loaded);
    }

    private static List<String> shrink(List<String> raw) {
        return raw == null || raw.isEmpty() ? null : List.copyOf(raw);
    }

    private static String blankToNull(String raw) {
        return raw == null || raw.isBlank() ? null : raw;
    }
}

package com.md.agentplatform.server.agent.middleware;

import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Trace 采集所需的装配期静态目录。
 *
 * <p>这里只缓存“这个 agent 是如何装配的”快照，不保存任何 run 运行态。
 * 运行态仍在 {@link AgentTraceRunState}，以免共享 middleware 时跨 run 串数据。
 */
final class AgentTraceCatalog {

    private final Map<String, String> agentKinds = new ConcurrentHashMap<>();
    private final Map<String, ContextPolicy> contextPolicies = new ConcurrentHashMap<>();
    private final Map<String, List<String>> agentSkills = new ConcurrentHashMap<>();
    private final Map<String, List<String>> agentMcpServers = new ConcurrentHashMap<>();
    private final Map<String, Map<String, AgentTraceRuntime.ToolIdentity>> agentTools =
            new ConcurrentHashMap<>();
    private final Map<String, List<AgentTraceRuntime.SkillToolGroupBinding>> skillGroups =
            new ConcurrentHashMap<>();

    record ContextPolicy(
            String mode,
            Integer maxContextTokens,
            String memoryFlushMode,
            Long memoryFlushIntervalMs) {
    }

    void registerAgentKind(String agentName, String agentKind) {
        if (agentName != null && !agentName.isBlank() && agentKind != null) {
            agentKinds.put(agentName, agentKind);
        }
    }

    String agentKind(String agentName) {
        return agentName == null ? null : agentKinds.get(agentName);
    }

    void registerContextPolicy(String agentName, ContextPolicy policy) {
        if (agentName != null && !agentName.isBlank() && policy != null) {
            contextPolicies.put(agentName, policy);
        }
    }

    ContextPolicy contextPolicy(String agentName) {
        return agentName == null ? null : contextPolicies.get(agentName);
    }

    void registerResources(String agentName, List<String> skills, List<String> mcpServers) {
        if (agentName == null || agentName.isBlank()) {
            return;
        }
        agentSkills.put(agentName, skills == null ? List.of() : List.copyOf(skills));
        agentMcpServers.put(agentName, mcpServers == null ? List.of() : List.copyOf(mcpServers));
    }

    List<String> skills(String agentName) {
        return agentSkills.getOrDefault(agentName, List.of());
    }

    List<String> mcpServers(String agentName) {
        return agentMcpServers.getOrDefault(agentName, List.of());
    }

    void registerTools(String agentName,
                       Map<String, AgentTraceRuntime.ToolIdentity> identities) {
        if (agentName == null || agentName.isBlank()) {
            return;
        }
        agentTools.put(agentName, identities == null ? Map.of() : Map.copyOf(identities));
    }

    Map<String, AgentTraceRuntime.ToolIdentity> tools(String agentName) {
        return agentTools.getOrDefault(agentName, Map.of());
    }

    void registerSkillGroups(String agentName,
                             List<AgentTraceRuntime.SkillToolGroupBinding> groups) {
        if (agentName == null || agentName.isBlank()) {
            return;
        }
        skillGroups.put(agentName, groups == null ? List.of() : List.copyOf(groups));
    }

    List<AgentTraceRuntime.SkillToolGroupBinding> skillGroups(String agentName) {
        return skillGroups.getOrDefault(agentName, List.of());
    }
}

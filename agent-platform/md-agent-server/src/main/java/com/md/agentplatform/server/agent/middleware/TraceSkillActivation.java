package com.md.agentplatform.server.agent.middleware;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/** 将 Skill 资源读取结果翻译成真实工具组激活事实。 */
final class TraceSkillActivation {

    private final AgentTraceCatalog catalog;

    TraceSkillActivation(AgentTraceCatalog catalog) {
        this.catalog = catalog;
    }

    void enrich(
            Map<String, Object> output,
            String agentName,
            String skillId,
            String path,
            Set<String> groupsBefore,
            Set<String> groupsAfter,
            String resultState) {
        List<AgentTraceRuntime.SkillToolGroupBinding> bound = catalog.skillGroups(agentName)
                .stream()
                .filter(group -> skillNamesMatch(group.skillName(), skillId))
                .toList();
        Set<String> activatedGroups = new LinkedHashSet<>();
        Set<String> newlyActivatedGroups = new LinkedHashSet<>();
        Set<String> availableTools = new LinkedHashSet<>();
        Set<String> newlyActivatedTools = new LinkedHashSet<>();
        for (AgentTraceRuntime.SkillToolGroupBinding group : bound) {
            if (!groupsAfter.contains(group.groupKey())) {
                continue;
            }
            activatedGroups.add(group.groupKey());
            availableTools.addAll(group.toolNames());
            if (!groupsBefore.contains(group.groupKey())) {
                newlyActivatedGroups.add(group.groupKey());
                newlyActivatedTools.addAll(group.toolNames());
            }
        }
        boolean failed = !"SUCCESS".equals(resultState);
        boolean alreadyActive = !failed && !activatedGroups.isEmpty()
                && newlyActivatedGroups.isEmpty();
        output.put("skillId", skillId);
        output.put("skillPath", path);
        output.put("skillResourceStatus", failed ? "FAILED" : "LOADED");
        output.put("activeToolGroups", new ArrayList<>(activatedGroups));
        output.put("newlyActivatedGroups", new ArrayList<>(newlyActivatedGroups));
        output.put("availableTools", new ArrayList<>(availableTools));
        output.put("newlyActivatedTools", new ArrayList<>(newlyActivatedTools));
        output.put("alreadyActive", alreadyActive);
        output.put("toolGroupActivationStatus", failed
                ? "FAILED"
                : bound.isEmpty() ? "NO_TOOL_GROUP"
                : !newlyActivatedGroups.isEmpty() ? "ACTIVATED"
                : !activatedGroups.isEmpty() ? "ALREADY_ACTIVE"
                : "NOT_ACTIVATED");
    }

    static boolean skillNamesMatch(String configuredName, String loadedSkillId) {
        String configured = configuredName == null ? "" : configuredName.trim();
        String loaded = loadedSkillId == null ? "" : loadedSkillId.trim();
        if (configured.isEmpty() || loaded.isEmpty()) {
            return false;
        }
        if (configured.equals(loaded)) {
            return true;
        }
        return loaded.startsWith(configured + "_")
                && loaded.substring(configured.length() + 1)
                        .matches("[a-z0-9][a-z0-9._-]*");
    }
}

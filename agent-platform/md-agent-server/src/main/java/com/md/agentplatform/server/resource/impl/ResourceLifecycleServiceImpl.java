package com.md.agentplatform.server.resource.impl;

import com.md.agentplatform.server.controlplane.ControlPlanePublishService;
import com.md.agentplatform.server.controlplane.ControlPlanePublishService.PublishResult;
import com.md.agentplatform.server.controlplane.store.ControlPlaneStore;
import com.md.agentplatform.server.controlplane.store.ResourceType;
import com.md.agentplatform.server.controlplane.store.ResourceVersionInfo;
import com.md.agentplatform.server.resource.ResourceAdminException;
import com.md.agentplatform.server.resource.ResourceLifecycleService;
import org.springframework.stereotype.Service;

import java.util.List;

/** Prompt、Skill、MCP 共用的生命周期流程。 */
@Service
public class ResourceLifecycleServiceImpl implements ResourceLifecycleService {

    private final ControlPlaneStore store;
    private final ControlPlanePublishService publishService;

    public ResourceLifecycleServiceImpl(
            ControlPlaneStore store,
            ControlPlanePublishService publishService) {
        this.store = store;
        this.publishService = publishService;
    }

    @Override
    public void delete(ResourceType type, String name, Runnable deleteAction) {
        if (!exists(type, name)) {
            throw ResourceAdminException.notFound(type.name().toLowerCase(), name);
        }
        List<String> referencing = store.findReferencingAgents(type, name);
        if (!referencing.isEmpty()) {
            throw ResourceAdminException.referenced(
                    "被 " + referencing.size() + " 个 agent 引用，不能删除",
                    "referencingAgents",
                    referencing);
        }
        deleteAction.run();
    }

    @Override
    public PublishResult publish(ResourceType type, String name, String operator, String changeNote) {
        requireExists(type, name);
        return publishService.publish(type, name, operator(operator), changeNote);
    }

    @Override
    public PublishResult rollback(ResourceType type, String name, int version, String operator) {
        requireExists(type, name);
        return publishService.rollback(type, name, version, operator(operator));
    }

    @Override
    public List<ResourceVersionInfo> versions(ResourceType type, String name) {
        return store.listVersions(type, name);
    }

    private void requireExists(ResourceType type, String name) {
        if (!exists(type, name)) {
            throw ResourceAdminException.notFound(type.name().toLowerCase(), name);
        }
    }

    private boolean exists(ResourceType type, String name) {
        return switch (type) {
            case PROMPT -> store.findPrompt(name) != null;
            case SKILL -> store.findSkillMeta(name) != null;
            case MCP -> store.findMcpServer(name) != null;
            case MODEL -> store.findModel(name) != null;
            case AGENT -> store.findAgent(name) != null;
            case CHANNEL -> store.findChannel(name) != null;
            case WORKFLOW -> store.findWorkflow(name) != null;
        };
    }

    private static String operator(String raw) {
        return raw == null || raw.isBlank() ? "console" : raw.trim();
    }
}

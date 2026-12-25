package com.md.agentplatform.server.agent;

import com.md.agentplatform.model.agent.model.AgentDefinition;
import com.md.agentplatform.model.agent.model.ToolDefinitionKind;
import com.md.agentplatform.model.agent.model.ToolMeta;
import com.md.agentplatform.model.toolgroup.model.ToolGroupSpec;
import com.md.agentplatform.server.agent.middleware.AgentTraceRuntime;
import com.md.agentplatform.server.environment.EnvironmentInstanceToolInterceptor;
import com.md.agentplatform.server.permission.CompiledAgentPermission;
import com.md.agentplatform.server.tool.environment.ListEnvironmentInstances;
import io.agentscope.core.tool.AgentTool;
import io.agentscope.core.tool.Toolkit;
import io.agentscope.core.tool.ToolkitConfig;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.ApplicationContext;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/** 本地工具、MCP、动态 SkillToolGroup 的装配。 */
final class AgentToolkitAssembler {

    private static final Logger log = LoggerFactory.getLogger(AgentToolkitAssembler.class);

    private final ApplicationContext applicationContext;
    private final ToolCatalog toolCatalog;
    private final AgentTraceRuntime runTraceMiddleware;
    private final EnvironmentInstanceToolInterceptor environmentInterceptor;
    private final ListEnvironmentInstances listEnvironmentInstances;
    private final DbMcpClientFactory dbMcpClientFactory;

    AgentToolkitAssembler(
            ApplicationContext applicationContext,
            ToolCatalog toolCatalog,
            AgentTraceRuntime runTraceMiddleware,
            EnvironmentInstanceToolInterceptor environmentInterceptor,
            ListEnvironmentInstances listEnvironmentInstances,
            DbMcpClientFactory dbMcpClientFactory) {
        this.applicationContext = applicationContext;
        this.toolCatalog = toolCatalog;
        this.runTraceMiddleware = runTraceMiddleware;
        this.environmentInterceptor = environmentInterceptor;
        this.listEnvironmentInstances = listEnvironmentInstances;
        this.dbMcpClientFactory = dbMcpClientFactory;
    }

    Toolkit build(AgentDefinition def, CompiledAgentPermission permission) {
        Toolkit toolkit = environmentInterceptor == null
                ? new Toolkit()
                : new Toolkit(ToolkitConfig.builder()
                        .interceptor(environmentInterceptor)
                        .build());
        Toolkit discovered = new Toolkit();
        Map<String, List<ToolMeta>> toolsByBean = toolCatalog.groupedByBeanName();
        List<String> effectiveTools = effectiveTools(def);
        for (String name : effectiveTools) {
            discovered.registerTool(getBean(name, Object.class));
        }
        for (String beanName : effectiveTools) {
            for (ToolMeta meta : toolsByBean.getOrDefault(beanName, List.of())) {
                AgentTool delegate = discovered.getTool(meta.name());
                if (delegate == null) continue;
                List<String> parameterRules =
                        permission.parameterRuleContents().getOrDefault(meta.name(), List.of());
                toolkit.registerAgentTool(
                        parameterRules.isEmpty() || meta.kind() == ToolDefinitionKind.AGENT_TOOL
                                ? delegate
                                : new PermissionAwareTool(delegate));
            }
        }
        if (listEnvironmentInstances != null
                && !toolkit.getToolNames().contains("list-environment-instances")) {
            toolkit.registerTool(listEnvironmentInstances);
        }
        Set<String> localToolNames = new LinkedHashSet<>(toolkit.getToolNames());
        List<McpServerBinding> mcpBindings = resolveMcpBindings(def);
        registerMcpClients(toolkit, mcpBindings);
        registerSkillToolGroups(toolkit, def);
        Map<String, AgentTraceRuntime.ToolIdentity> identities = new LinkedHashMap<>();
        for (String toolName : localToolNames) {
            identities.put(toolName, new AgentTraceRuntime.ToolIdentity("LOCAL", null));
        }
        for (McpServerBinding binding : mcpBindings) {
            for (String toolName : binding.toolNames()) {
                identities.put(toolName,
                        new AgentTraceRuntime.ToolIdentity("MCP", binding.name()));
            }
        }
        if (runTraceMiddleware != null) {
            runTraceMiddleware.registerToolIdentities(def.getName(), identities);
        }
        return toolkit;
    }

    void registerSkillToolGroups(Toolkit toolkit, AgentDefinition def) {
        List<AgentTraceRuntime.SkillToolGroupBinding> traceBindings = new ArrayList<>();
        if (def.getToolGroups().isEmpty()) {
            registerTraceBindings(def, traceBindings);
            return;
        }
        if (def.getType() == AgentDefinition.Type.HARNESS) {
            registerTraceBindings(def, traceBindings);
            log.info("[Agent] {} 为 HARNESS，工具组 {} 的成员直接生效，不创建 inactive SkillToolGroup",
                    def.getName(),
                    def.getToolGroups().stream().map(ToolGroupSpec::groupKey).toList());
            return;
        }
        Map<String, List<ToolMeta>> catalog = toolCatalog.groupedByBeanName();
        Set<String> directBeans = new HashSet<>(def.getDirectTools());
        for (ToolGroupSpec group : def.getToolGroups()) {
            if (!notBlank(group.skillName())) continue;
            LinkedHashSet<String> runtimeToolNames = new LinkedHashSet<>();
            for (String beanName : group.toolBeanNames()) {
                if (directBeans.contains(beanName)) continue;
                for (ToolMeta meta : catalog.getOrDefault(beanName, List.of())) {
                    runtimeToolNames.add(meta.name());
                }
            }
            if (runtimeToolNames.isEmpty()) {
                log.warn("[Agent] {} 的工具组 {} 没有可动态激活的成员（成员可能全部被直接绑定覆盖）",
                        def.getName(), group.groupKey());
                continue;
            }
            String description = notBlank(group.description())
                    ? group.description()
                    : group.displayName();
            toolkit.createSkillToolGroup(
                    group.groupKey(), description, false, group.skillName());
            for (String toolName : runtimeToolNames) {
                toolkit.addToolToGroup(group.groupKey(), toolName);
            }
            traceBindings.add(new AgentTraceRuntime.SkillToolGroupBinding(
                    group.groupKey(), group.skillName(), List.copyOf(runtimeToolNames)));
            log.info("[Agent] {} 注册 SkillToolGroup: group={}, skill={}, tools={}",
                    def.getName(), group.groupKey(), group.skillName(), runtimeToolNames);
        }
        registerTraceBindings(def, traceBindings);
    }

    static void registerMcpClients(Toolkit toolkit, List<McpServerBinding> bindings) {
        for (McpServerBinding binding : bindings) {
            if (binding.filtered()) {
                log.info("[MCP] {} 工具过滤: enable={} disable={}",
                        binding.name(), binding.enableTools(), binding.disableTools());
            }
            toolkit.registration()
                    .mcpClient(binding.client())
                    .enableTools(binding.enableTools())
                    .disableTools(binding.disableTools())
                    .apply();
        }
    }

    List<String> effectiveTools(AgentDefinition def) {
        LinkedHashSet<String> names = new LinkedHashSet<>(def.getTools());
        if (def.getType() == AgentDefinition.Type.HARNESS
                && applicationContext.containsBean("artifactExportTool")) {
            names.add("artifactExportTool");
        } else {
            names.remove("artifactExportTool");
        }
        return List.copyOf(names);
    }

    private List<McpServerBinding> resolveMcpBindings(AgentDefinition def) {
        List<String> mcpNames = def.getMcpNames();
        if (mcpNames == null || mcpNames.isEmpty()) {
            return List.of();
        }
        List<McpServerBinding> bindings = dbMcpClientFactory.resolveAll(mcpNames);
        if (bindings.size() < mcpNames.size()) {
            log.warn("[Agent] {} 的 MCP 未全部挂载: 成功 {}/{}，缺失原因见上方的 [MCP] 行",
                    def.getName(), bindings.size(), mcpNames.size());
        }
        log.info("[Agent] {} 挂载 MCP: {} (成功 {} 个)", def.getName(), mcpNames, bindings.size());
        return bindings;
    }

    private void registerTraceBindings(
            AgentDefinition def,
            List<AgentTraceRuntime.SkillToolGroupBinding> traceBindings) {
        if (runTraceMiddleware != null) {
            runTraceMiddleware.registerSkillToolGroups(def.getName(), traceBindings);
        }
    }

    private <T> T getBean(String name, Class<T> type) {
        try {
            return applicationContext.getBean(name, type);
        } catch (Exception error) {
            throw new IllegalStateException("Bean 不存在: " + name, error);
        }
    }

    private static boolean notBlank(String value) {
        return value != null && !value.isBlank();
    }
}

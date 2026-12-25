package com.md.agentplatform.server.agent;

import com.md.agentplatform.model.agent.model.AgentDefinition;

import com.md.agentplatform.model.agent.model.ToolMeta;

import com.md.agentplatform.model.toolgroup.model.ToolGroupSpec;
import com.md.agentplatform.server.agent.middleware.AgentTraceRuntime;
import io.agentscope.core.tool.SkillToolGroup;
import io.agentscope.core.tool.Tool;
import io.agentscope.core.tool.ToolGroup;
import io.agentscope.core.tool.Toolkit;
import org.junit.jupiter.api.Test;
import org.springframework.context.ApplicationContext;
import org.springframework.test.util.ReflectionTestUtils;

import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertNull;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertInstanceOf;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class ConfigurableAgentBuilderToolGroupTest {

    @Test
    void legacyTraceMiddlewareNameInStoredAgentConfigIsIgnored() {
        ConfigurableAgentBuilder builder = new ConfigurableAgentBuilder();
        Object resolved = ReflectionTestUtils.invokeMethod(
                builder, "configuredMiddleware", "agentRunTraceMiddleware");
        assertNull(resolved);
    }

    @Test
    void registersInactiveSkillToolGroupAndKeepsDirectToolsOutsideIt() {
        ToolCatalog catalog = mock(ToolCatalog.class);
        when(catalog.groupedByBeanName()).thenReturn(Map.of(
                "demoTool", List.of(new ToolMeta("demo_tool", "demoTool", "demo", List.of())),
                "directTool", List.of(new ToolMeta("direct_tool", "directTool", "direct", List.of()))));

        ConfigurableAgentBuilder builder = new ConfigurableAgentBuilder();
        ReflectionTestUtils.setField(builder, "toolCatalog", catalog);
        AgentTraceRuntime trace = mock(AgentTraceRuntime.class);
        ReflectionTestUtils.setField(builder, "runTraceMiddleware", trace);

        Toolkit toolkit = new Toolkit();
        toolkit.registerTool(new DemoTool());
        AgentDefinition definition = new AgentDefinition();
        definition.setName("group-test");
        definition.setDirectTools(List.of("directTool"));
        definition.setToolGroups(List.of(new ToolGroupSpec(
                "ops_group",
                "Ops",
                "Operations tools",
                "ops-skill",
                List.of("demoTool", "directTool"))));

        builder.registerSkillToolGroups(toolkit, definition);

        ToolGroup group = toolkit.getToolGroup("ops_group");
        assertInstanceOf(SkillToolGroup.class, group);
        SkillToolGroup skillGroup = (SkillToolGroup) group;
        assertEquals("ops-skill", skillGroup.getActivateOnSkill());
        assertFalse(skillGroup.isActive(), "工具组必须等 Skill 加载后再激活");
        assertTrue(skillGroup.containsTool("demo_tool"));
        assertFalse(skillGroup.containsTool("direct_tool"),
                "Agent 直接绑定的工具始终可用，不应被 Skill 激活状态反向控制");
        org.mockito.Mockito.verify(trace).registerSkillToolGroups(
                "group-test",
                List.of(new AgentTraceRuntime.SkillToolGroupBinding(
                        "ops_group", "ops-skill", List.of("demo_tool"))));
    }

    @Test
    void harnessToolGroupsStayActiveBecauseHarnessDoesNotLoadReactSkillGroups() {
        ToolCatalog catalog = mock(ToolCatalog.class);
        when(catalog.groupedByBeanName()).thenReturn(Map.of(
                "demoTool", List.of(new ToolMeta("demo_tool", "demoTool", "demo", List.of()))));

        ConfigurableAgentBuilder builder = new ConfigurableAgentBuilder();
        ReflectionTestUtils.setField(builder, "toolCatalog", catalog);
        AgentTraceRuntime trace = mock(AgentTraceRuntime.class);
        ReflectionTestUtils.setField(builder, "runTraceMiddleware", trace);

        Toolkit toolkit = new Toolkit();
        toolkit.registerTool(new DemoTool());
        AgentDefinition definition = new AgentDefinition();
        definition.setName("harness-group-test");
        definition.setType(AgentDefinition.Type.HARNESS);
        definition.setToolGroups(List.of(new ToolGroupSpec(
                "ops_group", "Ops", "Operations tools", "ops-skill",
                List.of("demoTool"))));

        builder.registerSkillToolGroups(toolkit, definition);

        assertNull(toolkit.getToolGroup("ops_group"),
                "HARNESS 不应创建 inactive SkillToolGroup，否则普通已注册工具会被隐藏");
        assertTrue(toolkit.getToolNames().contains("demo_tool"));
        org.mockito.Mockito.verify(trace)
                .registerSkillToolGroups("harness-group-test", List.of());
    }

    @Test
    void artifactToolsAreAutoBoundOnlyToHarnessAgents() {
        ConfigurableAgentBuilder builder = new ConfigurableAgentBuilder();
        ApplicationContext context = mock(ApplicationContext.class);
        when(context.containsBean("artifactExportTool")).thenReturn(true);
        ReflectionTestUtils.setField(builder, "applicationContext", context);

        AgentDefinition harness = new AgentDefinition();
        harness.setName("harness-agent");
        harness.setType(AgentDefinition.Type.HARNESS);
        harness.setTools(List.of("baseTool"));
        List<String> harnessTools = ReflectionTestUtils.invokeMethod(
                builder, "effectiveTools", harness);
        assertTrue(harnessTools.contains("artifactExportTool"));

        AgentDefinition react = new AgentDefinition();
        react.setName("react-agent");
        react.setType(AgentDefinition.Type.REACT);
        react.setTools(List.of("baseTool", "artifactExportTool"));
        List<String> reactTools = ReflectionTestUtils.invokeMethod(
                builder, "effectiveTools", react);
        assertFalse(reactTools.contains("artifactExportTool"),
                "普通 REACT Agent 不应自动或显式绑定产物工具");
    }

    static class DemoTool {
        @Tool(name = "demo_tool", description = "demo tool")
        public String demo() {
            return "ok";
        }

        @Tool(name = "direct_tool", description = "direct tool")
        public String direct() {
            return "ok";
        }
    }
}

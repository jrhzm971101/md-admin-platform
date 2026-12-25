package com.md.agentplatform.server.environment;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.md.agentplatform.server.config.EnvironmentProperties;
import com.md.agentplatform.server.config.EnvironmentRegistry;
import com.md.agentplatform.server.tool.nacos.GetConfigList;
import com.md.agentplatform.server.tool.environment.ListEnvironmentInstances;
import io.agentscope.core.message.ToolResultBlock;
import io.agentscope.core.message.ToolUseBlock;
import io.agentscope.core.tool.AgentTool;
import io.agentscope.core.tool.Tool;
import io.agentscope.core.tool.ToolCallParam;
import io.agentscope.core.tool.Toolkit;
import io.agentscope.core.tool.ToolkitConfig;
import io.agentscope.core.tool.ToolInvocation;
import io.agentscope.core.tool.ToolParam;
import io.agentscope.core.model.ToolSchema;
import org.junit.jupiter.api.Test;
import org.springframework.test.util.ReflectionTestUtils;
import reactor.core.publisher.Mono;

import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/** 多实例工具链：发现接口、工具调用上下文、EnvironmentRegistry 实例路由。 */
class EnvironmentInstanceFeatureTest {

    static class InstanceProbeTool {
        final AtomicReference<String> seen = new AtomicReference<>();

        @Tool(name = "instance-probe", description = "test probe")
        public String probe(
                @ToolParam(name = "instance", required = false) String instance) {
            seen.set(EnvironmentInstanceContext.current());
            return String.valueOf(EnvironmentInstanceContext.current());
        }
    }

    @Test
    void interceptorBindsInstanceForTheWholeToolCallAndRestoresThread() {
        EnvironmentInstanceToolInterceptor interceptor = new EnvironmentInstanceToolInterceptor();
        AtomicReference<String> seen = new AtomicReference<>();
        ToolInvocation invocation = new ToolInvocation(
                "get-nacos-config",
                mock(AgentTool.class),
                Map.of("environment", "ghana-test", "instance", "ghana-test-offline"),
                null,
                null,
                "nacos_agent");

        ToolResultBlock result = interceptor.intercept(invocation, next ->
                Mono.fromCallable(() -> {
                    seen.set(EnvironmentInstanceContext.current());
                    return ToolResultBlock.text("ok");
                })).block();

        assertTrue(result != null && !result.getOutput().isEmpty());
        assertEquals("ghana-test-offline", seen.get());
        assertNull(EnvironmentInstanceContext.current(), "工具结束后必须清理线程上下文");
    }

    @Test
    void realToolkitExecutionPropagatesInstanceToAnnotatedTool() {
        InstanceProbeTool probe = new InstanceProbeTool();
        Toolkit toolkit = new Toolkit(ToolkitConfig.builder()
                .interceptor(new EnvironmentInstanceToolInterceptor())
                .build());
        toolkit.registerTool(probe);

        ToolResultBlock result = toolkit.callTool(ToolCallParam.builder()
                .toolUseBlock(ToolUseBlock.builder()
                        .id("probe-1")
                        .name("instance-probe")
                        .input(Map.of("instance", "ghana-test-offline"))
                        .build())
                .input(Map.of("instance", "ghana-test-offline"))
                .build()).block();

        assertTrue(result != null && result.getOutput() != null);
        assertEquals("ghana-test-offline", probe.seen.get());
        assertNull(EnvironmentInstanceContext.current());
    }

    @Test
    void singleArgumentRegistryAccessorUsesCurrentToolInstance() {
        EnvironmentCatalog catalog = mock(EnvironmentCatalog.class);
        EnvironmentProperties.Nacos expected = new EnvironmentProperties.Nacos();
        expected.setServerAddr("http://offline-nacos");
        when(catalog.project("ghana-test", "nacos", "ghana-test-offline",
                EnvironmentProperties.Nacos.class)).thenReturn(expected);
        EnvironmentRegistry registry = new EnvironmentRegistry(catalog);

        String previous = EnvironmentInstanceContext.push("ghana-test-offline");
        try {
            assertSame(expected, registry.nacos("ghana-test"));
        } finally {
            EnvironmentInstanceContext.restore(previous);
        }
        verify(catalog).project("ghana-test", "nacos", "ghana-test-offline",
                EnvironmentProperties.Nacos.class);
    }

    @Test
    void listEnvironmentInstancesReturnsDiscoverableSafeMetadata() throws Exception {
        EnvironmentCatalog catalog = mock(EnvironmentCatalog.class);
        when(catalog.listBoundInstances("ghana-test", "nacos")).thenReturn(List.of(
                new EnvironmentCatalog.BoundInstanceView(
                        "ghana-test", "加纳测试", "nacos", "Nacos",
                        "ghana-test", "加纳测试环境Nacos", false),
                new EnvironmentCatalog.BoundInstanceView(
                        "ghana-test", "加纳测试", "nacos", "Nacos",
                        "ghana-test-offline", "加纳跑批离线Nacos", false)));
        ListEnvironmentInstances tool = new ListEnvironmentInstances();
        ReflectionTestUtils.setField(tool, "environmentCatalog", catalog);

        JsonNode result = new ObjectMapper().readTree(tool.list("ghana-test", "nacos"));

        assertTrue(result.path("success").asBoolean());
        JsonNode group = result.path("environments").get(0).path("groups").get(0);
        assertEquals("nacos", group.path("group").asText());
        assertTrue(group.path("instanceSelectionRequired").asBoolean());
        assertEquals(2, group.path("instances").size());
        assertEquals("ghana-test-offline", group.path("instances").get(1).path("instance").asText());
        assertEquals("加纳跑批离线Nacos",
                group.path("instances").get(1).path("instanceDisplayName").asText());
        assertFalse(result.toString().contains("password"));
        assertFalse(result.toString().contains("token"));
    }

    @Test
    @SuppressWarnings("unchecked")
    void environmentDependentToolsExposeOptionalInstanceParameter() {
        Toolkit toolkit = new Toolkit();
        toolkit.registerTool(new GetConfigList());
        ToolSchema schema = toolkit.getToolSchemas().stream()
                .filter(item -> "get-nacos-config-list".equals(item.getName()))
                .findFirst().orElseThrow();
        Map<String, Object> parameters = (Map<String, Object>) schema.getParameters();
        Map<String, Object> properties = (Map<String, Object>) parameters.get("properties");
        assertTrue(properties.containsKey("instance"));
        assertFalse(((List<String>) parameters.get("required")).contains("instance"));
    }
}

package com.md.agentplatform.server.chat;

import com.md.agentplatform.model.agent.model.AgentDefinition;
import com.md.agentplatform.model.agent.model.ToolMeta;
import com.md.agentplatform.model.chat.model.ApprovalMode;
import com.md.agentplatform.model.permission.model.PermissionRuleTargetRef;
import com.md.agentplatform.model.permission.response.PermissionRuleView;
import com.md.agentplatform.model.toolgroup.model.ToolGroupSpec;
import com.md.agentplatform.server.agent.AgentDefinitionResolver;
import com.md.agentplatform.server.agent.ToolCatalog;
import com.md.agentplatform.server.permission.PermissionRuleAdminService;
import io.agentscope.core.message.ToolUseBlock;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class ApprovalPolicyResolverTest {

    private final PermissionRuleAdminService rules = mock(PermissionRuleAdminService.class);
    private final AgentDefinitionResolver definitions = mock(AgentDefinitionResolver.class);
    private final ToolCatalog tools = mock(ToolCatalog.class);
    private final ApprovalPolicyResolver resolver =
            new ApprovalPolicyResolver(rules, definitions, tools);

    @Test
    void productionDeleteRequiresAdminWhileDevelopmentQueryStaysWithUser() {
        when(definitions.resolve("agent")).thenReturn(definition());
        when(tools.list()).thenReturn(List.of(
                new ToolMeta("delete_data", "deleteDataTool", "删除数据", List.of()),
                new ToolMeta("query_database", "queryDatabaseTool", "查询数据库", List.of())));
        when(rules.list()).thenReturn(List.of(
                rule("delete-prod", "delete_data", "environment=prod", "ADMIN"),
                rule("query-dev", "query_database", "environment=dev", "SELF")));

        assertEquals(ApprovalMode.ADMIN, resolver.resolve("agent", List.of(
                call("delete_data", Map.of("environment", "prod")))));
        assertEquals(ApprovalMode.SELF, resolver.resolve("agent", List.of(
                call("query_database", Map.of("environment", "dev")))));
    }

    @Test
    void anyAdminToolEscalatesTheWholeBatch() {
        when(definitions.resolve("agent")).thenReturn(definition());
        when(tools.list()).thenReturn(List.of(
                new ToolMeta("delete_data", "deleteDataTool", "删除数据", List.of()),
                new ToolMeta("query_database", "queryDatabaseTool", "查询数据库", List.of())));
        when(rules.list()).thenReturn(List.of(
                rule("delete-prod", "delete_data", "environment=prod", "ADMIN"),
                rule("query-dev", "query_database", "environment=dev", "SELF")));

        assertEquals(ApprovalMode.ADMIN, resolver.resolve("agent", List.of(
                call("query_database", Map.of("environment", "dev")),
                call("delete_data", Map.of("environment", "prod")))));
    }

    @Test
    void toolGroupRuleAppliesToItsMembers() {
        AgentDefinition definition = definition();
        definition.setDirectTools(List.of());
        definition.setToolGroups(List.of(new ToolGroupSpec(
                "data-write", "数据写入", null, "data-write-skill",
                List.of("deleteDataTool"))));
        when(definitions.resolve("agent")).thenReturn(definition);
        when(tools.list()).thenReturn(List.of(
                new ToolMeta("delete_data", "deleteDataTool", "删除数据", List.of())));
        when(rules.list()).thenReturn(List.of(new PermissionRuleView(
                "group-approval", "工具组审批", null, "ASK", "ADMIN", null,
                true, 1,
                List.of(new PermissionRuleTargetRef("TOOL_GROUP", "data-write")),
                1L, 1L, "test", "test")));

        assertEquals(ApprovalMode.ADMIN, resolver.resolve("agent", List.of(
                call("delete_data", Map.of()))));
    }

    private static AgentDefinition definition() {
        AgentDefinition definition = new AgentDefinition();
        definition.setName("agent");
        definition.setDirectTools(List.of("deleteDataTool", "queryDatabaseTool"));
        return definition;
    }

    private static PermissionRuleView rule(
            String key, String tool, String content, String approvalMode) {
        return new PermissionRuleView(
                key,
                key,
                null,
                "ASK",
                approvalMode,
                content,
                true,
                1,
                List.of(new PermissionRuleTargetRef("TOOL", tool)),
                1L,
                1L,
                "test",
                "test");
    }

    private static ToolUseBlock call(String name, Map<String, Object> input) {
        return new ToolUseBlock("call-" + name, name, input);
    }
}

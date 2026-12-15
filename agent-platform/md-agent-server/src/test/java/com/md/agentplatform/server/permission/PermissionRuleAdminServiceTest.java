package com.md.agentplatform.server.permission;

import com.md.agentplatform.model.permission.model.PermissionRuleTargetRef;
import com.md.agentplatform.model.permission.request.PermissionRuleUpsert;

import com.md.agentplatform.server.agent.ToolCatalog;
import com.md.agentplatform.model.agent.model.ToolMeta;
import com.md.agentplatform.model.common.exception.ControlPlaneValidationException;
import com.md.agentplatform.model.permission.entity.PermissionRuleEntity;
import com.md.agentplatform.model.permission.entity.PermissionRuleTargetEntity;
import com.md.agentplatform.model.toolgroup.entity.ToolGroupEntity;
import com.md.agentplatform.server.controlplane.store.mapper.PermissionRuleMapper;
import com.md.agentplatform.server.controlplane.store.mapper.PermissionRuleTargetMapper;
import com.md.agentplatform.server.controlplane.store.mapper.ToolGroupMapper;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

class PermissionRuleAdminServiceTest {

    private final PermissionRuleMapper ruleMapper = mock(PermissionRuleMapper.class);
    private final PermissionRuleTargetMapper targetMapper = mock(PermissionRuleTargetMapper.class);
    private final ToolGroupMapper toolGroupMapper = mock(ToolGroupMapper.class);
    private final ToolCatalog toolCatalog = mock(ToolCatalog.class);
    private final PermissionRuleAdminService service = new PermissionRuleAdminService(
            ruleMapper, targetMapper, toolGroupMapper, toolCatalog);

    @Test
    void createsMultiTargetRuleAndNormalizesBehavior() {
        when(toolCatalog.list()).thenReturn(List.of(
                new ToolMeta("delete_pod", "deletePodTool", "删除 Pod", List.of())));
        ToolGroupEntity group = new ToolGroupEntity();
        group.setGroupKey("k8s_write_tools");
        when(toolGroupMapper.selectById("k8s_write_tools")).thenReturn(group);

        boolean created = service.create(new PermissionRuleUpsert(
                "k8s-deny",
                "Kubernetes 写操作拒绝",
                null,
                "deny",
                null,
                null,
                true,
                List.of(
                        new PermissionRuleTargetRef("tool", "delete_pod"),
                        new PermissionRuleTargetRef("TOOL_GROUP", "k8s_write_tools"))), "itest");

        assertTrue(created);
        ArgumentCaptor<PermissionRuleEntity> rule = ArgumentCaptor.forClass(PermissionRuleEntity.class);
        verify(ruleMapper).insert(rule.capture());
        assertEquals("DENY", rule.getValue().getBehavior());
        assertEquals(1, rule.getValue().getVersion());
        verify(targetMapper, times(2)).insert(any(PermissionRuleTargetEntity.class));
    }

    @Test
    void rejectsRuleContentWhenToolGroupTargetIsPresent() {
        ToolGroupEntity group = new ToolGroupEntity();
        group.setGroupKey("k8s_write_tools");
        when(toolGroupMapper.selectById("k8s_write_tools")).thenReturn(group);

        ControlPlaneValidationException error = assertThrows(
                ControlPlaneValidationException.class,
                () -> service.create(new PermissionRuleUpsert(
                        "k8s-prod-deny",
                        "生产环境拒绝",
                        null,
                        "DENY",
                        null,
                        "environment == 'prod'",
                        true,
                        List.of(new PermissionRuleTargetRef("TOOL_GROUP", "k8s_write_tools"))), "itest"));

        assertTrue(error.getMessage().contains("ToolGroup"));
        verify(ruleMapper, never()).insert(any(PermissionRuleEntity.class));
        verify(targetMapper, never()).insert(any());
    }

    @Test
    void rejectsUnknownToolTarget() {
        when(toolCatalog.list()).thenReturn(List.of());

        ControlPlaneValidationException error = assertThrows(
                ControlPlaneValidationException.class,
                () -> service.create(new PermissionRuleUpsert(
                        "unknown-tool",
                        "未知工具",
                        null,
                        "ASK",
                        "SELF",
                        null,
                        true,
                        List.of(new PermissionRuleTargetRef("TOOL", "missing_tool"))), "itest"));

        assertTrue(error.getMessage().contains("工具不存在"));
    }

    @Test
    void askRuleNormalizesApprovalMode() {
        when(toolCatalog.list()).thenReturn(List.of(
                new ToolMeta("delete_data", "deleteDataTool", "删除数据", List.of())));

        assertTrue(service.create(new PermissionRuleUpsert(
                "delete-prod-approval",
                "生产删除审批",
                null,
                "ASK",
                "admin",
                "environment=prod",
                true,
                List.of(new PermissionRuleTargetRef("TOOL", "delete_data"))), "itest"));

        ArgumentCaptor<PermissionRuleEntity> rule = ArgumentCaptor.forClass(PermissionRuleEntity.class);
        verify(ruleMapper).insert(rule.capture());
        assertEquals("ADMIN", rule.getValue().getApprovalMode());
    }

    @Test
    void askRuleRejectsUnknownApprovalMode() {
        when(toolCatalog.list()).thenReturn(List.of(
                new ToolMeta("delete_data", "deleteDataTool", "删除数据", List.of())));

        ControlPlaneValidationException error = assertThrows(
                ControlPlaneValidationException.class,
                () -> service.create(new PermissionRuleUpsert(
                        "bad-approval",
                        "非法审批人",
                        null,
                        "ASK",
                        "MANAGER",
                        null,
                        true,
                        List.of(new PermissionRuleTargetRef("TOOL", "delete_data"))), "itest"));

        assertTrue(error.getMessage().contains("approval-mode"));
    }

    @Test
    void emptyRulePageDoesNotIssueEmptyInClause() {
        when(ruleMapper.selectCount(any())).thenReturn(0L);
        when(ruleMapper.selectList(any())).thenReturn(List.of());

        var page = service.listPage(null, null, 1, 10);

        assertEquals(0, page.total());
        assertTrue(page.items().isEmpty());
        verify(targetMapper, never()).findByRuleKeys(any());
    }
}

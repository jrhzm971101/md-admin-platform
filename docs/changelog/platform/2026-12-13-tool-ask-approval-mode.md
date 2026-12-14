# 工具 ASK 审批人模式

日期：2026-12-13

## 背景

此前所有 `ASK` 规则都进入同一个待确认工单，当前用户和管理员都能处理，谁先提交谁生效。
这无法表达以下差异：

- 查询数据库：申请人自行确认即可；
- 删除生产数据：必须由管理员审批，禁止申请人自行确认。

## 最终模型

`PermissionRule.behavior=ASK` 时增加 `approvalMode`：

| approvalMode | 含义 |
|---|---|
| `SELF` | 仅申请人可以确认 |
| `ADMIN` | 仅具备 `approval:review` 的管理员可以处理 |

只有 `ASK` 规则使用该字段；`ALLOW`、`DENY` 的值为 `null`。

## 运行期流程

```text
PermissionRule(ASK, SELF/ADMIN)
    -> AgentScope 产生 RequireUserConfirmEvent
    -> ApprovalPolicyResolver 按工具、ToolGroup、ruleContent 重新匹配
    -> 生成待确认工单并固化 approvalMode
    -> SELF：申请人调用 /api/agents/{agentId}/confirm
    -> ADMIN：工单进入 /api/tool-approvals，由审批人处理
```

工单创建后审批模式不可再变化，避免规则在等待期间被修改导致同一工单的处理主体漂移。

若一次 LLM 同时请求多个工具，只要其中一个命中 `ADMIN`，整张工单升级为管理员审批。

## 接口约束

- 当前用户确认接口只接受 `SELF`，管理员专用工单返回 HTTP 403；
- 用户自助工单不会出现在管理员审批中心；
- 管理员审批中心只展示 `ADMIN` 工单；
- 管理员审批接口仍由 `approval:review` 平台权限保护；
- 管理员审批完成后，Agent 继续使用原申请人、原会话恢复。

## 持久化

新增字段：

```sql
md_permission_rule.approval_mode  VARCHAR(32) NOT NULL DEFAULT 'SELF'
md_agent_confirmation.approval_mode VARCHAR(32) NOT NULL DEFAULT 'SELF'
```

已有规则和工单默认按 `SELF` 处理，保持兼容。

迁移脚本：

```text
agent-platform/md-agent-bootstrap/src/main/resources/db/approval-mode-upgrade-2026-12-13.sql
```

## 配置示例

```text
查询数据库
  behavior=ASK
  approvalMode=SELF

删除生产数据
  behavior=ASK
  ruleContent=environment=prod
  approvalMode=ADMIN
```

## 主要代码

- `ApprovalPolicyResolver`
- `ChatStreamService`
- `PendingConfirmation`
- `PendingConfirmationStore`
- `ToolApprovalController`
- `PermissionRuleAdminService`

## 测试

```text
ApprovalPolicyResolverTest
ChatStreamServiceTest
MyBatisPendingConfirmationStoreTest
PermissionRuleAdminServiceTest
ToolApprovalControllerTest
AgentChatControllerTest
PermissionRuleControllerTest
```

后端聚焦测试共 50 个，全部通过。

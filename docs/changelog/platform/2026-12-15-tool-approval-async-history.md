# 工具审批异步恢复与历史留存

日期：2026-12-15

## 背景

工具审批中心此前存在三个问题：

1. `POST /api/tool-approvals/{confirmationId}/decision` 直接返回 Agent 恢复执行的 SSE，
   审批页面必须等 Agent 完整回答结束才能结束请求；
2. 工单消费后只保留 `status=CONSUMED`，列表默认只查 `PENDING`，因此审批完成后记录消失；
3. 聊天页对所有 `ADMIN` 工单一律隐藏允许 / 拒绝按钮，当前登录账号即使是管理员也无法直接确认。

本次改造把“提交审批决定”和“恢复 Agent 执行”拆成两个生命周期。

## 一、审批提交立即返回

审批中心的决定接口改为普通 JSON：

```http
POST /api/tool-approvals/{confirmationId}/decision
Content-Type: application/json

{
  "decisions": [
    { "toolCallId": "call-1", "approved": true }
  ],
  "note": "允许执行"
}
```

成功响应：

```json
{
  "confirmationId": "cfm-xxx",
  "status": "ACCEPTED",
  "decision": "APPROVED",
  "resumeStatus": "SCHEDULED",
  "message": "审批已提交，Agent 将在后台继续执行"
}
```

执行顺序：

```text
校验工单与工具决定
  -> 原子更新 PENDING -> CONSUMED，同时写入决定 / 审批人 / 时间 / 备注 / SCHEDULED
  -> 提交后台恢复任务
  -> HTTP 立即返回 ACCEPTED
  -> 后台任务以原申请人、原会话恢复 Agent
  -> 回写 RUNNING -> COMPLETED / WAITING_APPROVAL / FAILED / CANCELLED
```

后台任务由 `agentExecutor` 执行，不依赖审批接口的 HTTP 连接或 SSE 生命周期。
如果执行器拒绝任务，工单会保留为 `resume_status=FAILED`，接口返回
`503 + APPROVAL_RESUME_DISPATCH_FAILED`，提示“审批已保存，但后台恢复任务提交失败”。

### 权限范围

- `SELF`：仍由申请人在聊天页确认，并通过 `/api/agents/{agentId}/confirm` 把恢复内容流回当前聊天；
- `ADMIN`：具备审批资格的账号在聊天页直接调用审批中心决定接口，提交后立即结束；
- 聊天页允许直接处理的账号与后端特权规则一致：
  `ADMIN`、`SUPER_ADMIN`、`agent:manage` 或显式 `approval:review`；
- 普通用户仍然只能看到“等待管理员审批”，不能自行放行；
- 管理员代他人审批时不修改申请人的工具权限规则；管理员同时是原申请人时，才允许“始终允许”。

## 二、审批记录完整留存

`md_agent_confirmation` 继续使用：

- `status`：`PENDING / CONSUMED / EXPIRED`；
- `decision`：`APPROVED / REJECTED / PARTIAL`；
- `decision_json`：逐条 `toolCallId / approved / applyToolRule` 快照；
- `consumed_by / consumed_at_ms / consume_mode`：审批人、决定时间与来源；
- `decision_note`：审批备注；
- `resume_status / resume_error / resume_started_at_ms / resume_completed_at_ms`：
  Agent 后台恢复生命周期和失败原因。

历史接口：

```http
GET /api/tool-approvals?limit=100
```

返回最近的管理员工单，包含待审批、已通过、已拒绝、部分通过、已过期记录。
数据库查询按 `approval_mode='ADMIN'` 过滤后再截取，避免大量 `SELF` 工单挤占历史窗口。
已处理工单不能再次提交，待办列表与历史记录是同一张持久化表的不同视图。

## 数据库迁移

```text
agent-platform/md-agent-bootstrap/src/main/resources/db/confirmation-history-upgrade-2026-12-15.sql
```

既有 `CONSUMED` 记录保留为历史记录；新增列的默认值为：

```text
resume_status = NOT_STARTED
decision / decision_json / decision_note / resume_error = NULL
```

## 异常约定

| 场景 | HTTP | code |
|---|---|---|
| 普通用户处理 ADMIN 工单 | 403 | `ADMIN_APPROVAL_REQUIRED` |
| 审批中心处理 SELF 工单 | 403 | `SELF_APPROVAL_ONLY` |
| 缺少审批平台权限 | 403 | `PLATFORM_PERMISSION_DENIED` |
| 工单不存在、重复处理或过期 | 400 | `BAD_REQUEST`（保留具体中文原因） |
| 决定缺少 / 多余 `toolCallId` | 400 | `BAD_REQUEST` |
| 审批已落库但后台任务提交失败 | 503 | `APPROVAL_RESUME_DISPATCH_FAILED` |

## 主要代码

- `ChatStreamService`：决定校验、原子消费、后台恢复与状态回写；
- `PendingConfirmationStore / MyBatisPendingConfirmationStore`：历史查询与消费；
- `PendingConfirmationMapper`：按审批人范围查询最近记录；
- `ToolApprovalController`：JSON 决策接口与历史列表；
- `ControlPlaneExceptionHandler`：审批权限与恢复调度异常；
- `AgentConfirmationEntity / ToolApprovalView / ToolApprovalDecisionResult`：持久化与响应模型。

## 验证

- `ChatStreamServiceTest`：23 个通过，包含“后台未完成时审批接口已返回”和“恢复失败原因落库”；
- `MyBatisPendingConfirmationStoreTest`：6 个通过；
- `ToolApprovalControllerTest`：2 个通过；
- 前端 `auth.test.ts / useChat.test.ts / routes.smoke.test.ts`：136 个通过；
- 前端 `vue-tsc --noEmit`：通过。

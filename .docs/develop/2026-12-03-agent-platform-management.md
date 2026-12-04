# 2026-12-03 Agent 平台管理页与工具审批

> 角色模型已在后续修订：平台角色继续由 IAM 只读维护；原 Agent“权限”页面已删除，
> 细粒度资源授权改为 Agent 本地“数据角色”。最终口径见
> [`2026-12-03-agent-data-role-and-api-authorization.md`](2026-12-03-agent-data-role-and-api-authorization.md)。

## 目标

在 Agent 控制台增加一组“平台管理”入口：

- 用户：只读查看 Agent 平台成员、平台角色和有效权限。
- 角色：维护 Agent 平台角色及其权限组合。
- 权限：维护 Agent 平台权限目录。
- 工具审批：集中处理 ASK 权限规则产生的待确认工具调用。
- 权限规则：从“能力资源”下移到同一管理分类。

## 前端

新增路由：

```text
/users
/roles
/permissions
/tool-approvals
```

`/permission-rules` 保留原路径，只移动菜单分组。侧栏分组顺序为：

```text
能力资源
接入
运行产物
平台管理
业务
```

“平台管理”组内顺序：

```text
用户 -> 角色 -> 权限 -> 工具审批 -> 权限规则
```

页面职责：

### 用户

- 调用 `GET /iam/members?platform=agent`。
- 展示用户名、全局身份、Agent 平台角色、有效权限和启停状态。
- 不提供写操作，账号与成员关系继续由 Personnel 平台维护，避免双写。

### 角色

- 调用 `/iam/roles?platform=agent` 的列表与 CRUD。
- 支持角色编码、名称、说明、启停状态和权限组合。
- 内置角色可以修改展示信息，但不能停用或删除。
- 删除仍分配给用户的角色会被 IAM 拒绝。

### 权限

- 调用 `/iam/permissions?platform=agent` 的列表与 CRUD。
- 支持菜单、按钮、接口三类权限，维护父级、排序和启停状态。
- 内置权限不能停用或删除；仍被角色引用的权限不能删除。

### 工具审批

- 调用 Agent 服务 `GET /api/tool-approvals`。
- 每条请求展示 Agent、申请人、会话、工具、原始参数和过期时间。
- 支持逐工具批准/拒绝，也支持全部允许/拒绝。
- 审批后从服务端缓存取回原工具参数，以原申请人和原会话恢复执行。

## 后端

新增：

```text
GET  /api/tool-approvals
POST /api/tool-approvals/{confirmationId}/decision
```

实现位于：

- `ToolApprovalController`
- `ChatStreamService#pendingApprovals`
- `ChatStreamService#decideApproval`
- `PendingConfirmationStore#list`
- `PendingConfirmationStore#takeForApproval`

安全边界：

- `md.security.enabled=false` 时保持本地可用。
- 开启安全后，审批接口要求 `SUPER_ADMIN` 或 Agent 平台 `approval:review` 权限。
- 工具参数不从审批请求体接收，审批人只能提交 `toolCallId + approved`。
- 一条确认只能被消费一次；用户自助确认和管理员审批并发时只有一个成功。

## 本地代理

- 门户开发服务器增加 `/agent-platform/** -> localhost:9091`。
- Agent 开发服务器增加 `/iam/** -> localhost:9090`。
- 生产环境继续由入口 Nginx 和网关转发，不改接口契约。

## 已知边界

- 审批队列保存在当前 Agent 进程内，默认 10 分钟过期；服务重启会丢失未处理请求。
- 当前尚未增加 `approval_mode=SELF|ADMIN`。所有 ASK 请求会进入审批中心，但申请人在
  原对话中仍可使用现有的本人确认能力。
- 审批恢复后的 Agent 输出会显示在当前审批页面；原对话页不会自动接回这次异步批准。
- 持久化审批工单、审批历史、超时策略和 SSE 主动通知属于下一阶段。

## 验证

前端：

```text
npm run typecheck -w agent-control-plane-console   通过
npm run build -w agent-control-plane-console       通过
npm run test -w agent-control-plane-console        202 tests passed
```

后端：

```text
mvn -pl agent-platform/md-agent-bootstrap -am -DskipTests package   通过
ChatStreamServiceTest                                              19 tests passed
```

真实接口：

```text
GET /iam/members?platform=agent          200 application/json
GET /iam/roles?platform=agent            200 application/json
GET /iam/permissions?platform=agent      200 application/json
GET /agent-platform/api/tool-approvals   200 application/json
```

临时角色与权限完成 create -> update -> delete，测试数据已清理。

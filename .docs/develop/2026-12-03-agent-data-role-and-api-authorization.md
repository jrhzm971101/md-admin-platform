# Agent 双层角色与 API 授权落地

## 1. 最终角色模型

Agent 平台采用两层角色，不再把“能否进入平台”和“能访问哪些业务资源”混在一个权限表里。

### 1.1 平台角色（IAM）

平台角色来自 `md_iam.iam_role`，通过 IAM REST API 查询：

```text
GET /iam/roles?platform=agent
```

平台角色负责：

- 是否属于 Agent 平台；
- 平台菜单可见性；
- 操作类别：只读、读写、审批、管理；
- JWT 中的 `platform_roles`、`platform_role_codes`、`platform_permissions`。

前端侧栏直接读取 JWT 的 `platform_permissions.agent` 过滤菜单：

- 只读用户看不到“平台管理”；
- 审批员只看到“工具审批”；
- 管理者看到“用户 / 角色 / 权限规则”；
- 超级管理员看到全部。

Agent 前端只读展示平台角色，不在 Agent 本地修改。按角色编码划分为：

| 编码 | 分类 | 能力 |
|---|---|---|
| `AGENT_USER` | 只读用户 | 使用获授权 Agent |
| `AGENT_APPROVER` | 审批者 | 只读 + 工具审批 |
| `AGENT_OPERATOR` | 管理者 | 读写 Agent 资源、维护数据角色 |
| `AGENT_ADMIN` | 超级管理员 | 全部 Agent 平台能力 |

`AGENT_OPERATOR` 额外绑定：

```text
access:member:read
access:resource_grant:manage
```

### 1.2 数据角色（Agent 本地）

数据角色只负责资源范围，不负责平台准入。由 Agent 平台自行维护：

```text
md_role
md_role_permission
md_role_user
```

`md_role`：角色定义。

```text
role_key / display_name / description / enabled
created_at_ms / updated_at_ms / created_by / updated_by
```

`md_role_permission`：角色到业务资源的绑定。

```text
role_key / resource_type / resource_key
```

`md_role_user`：用户到数据角色的绑定。

```text
role_key / user_id / created_at_ms / created_by
```

审计字段语义：

- `created_by` / `updated_by` 以及工具审批人使用 JWT `preferred_username`；
- `md_role_user.user_id` 使用 JWT `sub` 对应的数字 IAM 用户 ID；
- 资源 owner 默认可见判断使用 `preferred_username == created_by`；
- 数据角色授权查询使用数字 `user_id`。

## 2. 资源类型

数据角色支持以下资源：

| 类型 | 来源 | 默认可见 |
|---|---|---|
| `AGENT` | 控制面数据库 | 创建人可见 |
| `PROMPT` | 控制面数据库 | 创建人可见 |
| `SKILL` | 控制面数据库 | 创建人可见 |
| `MCP` | 控制面数据库 | 创建人可见 |
| `MODEL` | 控制面数据库 | 创建人可见 |
| `WORKFLOW` | 控制面数据库 | 创建人可见 |
| `CHANNEL` | 控制面数据库 | 创建人可见 |
| `TOOL_GROUP` | 控制面数据库 | 创建人可见 |
| `TOOL` | 代码扫描 | 默认不可见 |
| `MIDDLEWARE` | 代码扫描 | 默认不可见 |
| `ENVIRONMENT` | 环境目录 | 默认不可见 |

普通用户默认只能看到自己创建的资源。Tool、Middleware 这类代码扫描资源没有创建人，
必须由数据角色显式授权。其他用户创建的资源也必须在数据角色中授权。

`SUPER_ADMIN` 不受资源范围限制。

## 3. 管理接口

```text
GET    /api/data-roles
GET    /api/data-roles/resources
GET    /api/data-roles/{roleKey}
POST   /api/data-roles
PUT    /api/data-roles/{roleKey}
DELETE /api/data-roles/{roleKey}
```

列表资源目录会返回：

```text
resourceType / resourceKey / displayName / description / status
ownerId / defaultVisible / source
```

`source`：

- `DATABASE`：控制面资源；
- `CODE_SCAN`：Tool / Middleware，默认不可见。

## 4. API 校验

每次调用先满足平台操作权限，再判断资源范围。

### 4.0 2026-12-04 注解化重构

Controller 不再重复写资源校验。当前分为两个统一入口：

- `PlatformPermissionWebFilter`：统一处理 URL 级别的平台操作权限；
- `ResourceAccessAuthorizer`：作为 Spring Bean 被 `@PreAuthorize` 调用，校验具体资源范围。

示例：

```java
@PreAuthorize(
    "@resourceAccessAuthorizer.requireResource(authentication, 'AGENT', #name)")
public Mono<ResponseEntity<?>> detail(@PathVariable String name) {
    ...
}
```

Agent 调用：

```java
@PreAuthorize("hasAuthority('agent:use') and " +
    "@resourceAccessAuthorizer.requireAgentInvocation(authentication, #agentId)")
public ResponseEntity<?> chat(...) {
    ...
}
```

`authentication` 是 Spring Method Security 内置变量，不需要在 Controller 显式传 Jwt。
`ResourceAccessAuthorizer` 内部完成：

- `Jwt` 提取；
- 资源类型与键校验；
- 数据角色、资源创建人和 SUPER_ADMIN 判定；
- Agent 关联资源递归校验。

重构后 Controller 中不再出现：

```java
authorization.requirePermission(...)
authorization.requireResource(...)
requireAgentAccess(...)
```

列表接口仍需当前认证主体做数据范围过滤；聊天接口仍需 subject 作为记忆分区用户 ID。
除这两类业务输入外，Controller 不再为权限校验显式接收 `Jwt`。

### 4.1 平台操作权限

`AgentApiAuthorizationWebFilter` 统一检查 `/api/**`：

| 操作 | 所需平台权限 |
|---|---|
| 普通读接口 | `agent:use` |
| Agent/资源写接口 | `agent:manage` |
| 工具组写接口 | `tool_group:manage` |
| 权限规则写接口 | `permission_rule:manage` |
| 数据角色接口 | `access:resource_grant:manage` |
| 工具审批接口 | `approval:review` |

### 4.2 资源范围

控制器在返回列表前按数据角色过滤；详情、修改、删除、发布和运行前再次校验。
判定顺序：

```text
SUPER_ADMIN
  -> 平台操作权限通过后全部资源可见

普通用户
  -> 自己创建的资源默认可见
  -> 其他资源必须命中 md_role_user + md_role_permission
  -> Tool / Middleware 没有 owner，必须命中数据角色授权
```

当前已接入资源范围校验的控制器：

- Agent
- Prompt
- Skill
- MCP
- Tool / ToolGroup
- Middleware
- Model
- Workflow
- Channel
- Environment

## 5. Agent 调用校验

`POST /api/agents/{agentId}/chat` 在开始模型调用前检查：

1. JWT 具备 `agent:use`；
2. 当前用户可以访问目标 Agent；
3. Agent 关联的 Prompt 可访问；
4. 主模型和兜底模型可访问；
5. 直接工具与工具组内工具均可访问；
6. Skill、MCP、Middleware 可访问；
7. 环境可访问；
8. 子 Agent 及其关联资源递归可访问。

失败返回 `403`，错误中包含缺失的资源类型和资源键，例如：

```text
缺少 Agent 关联资源访问权限: PROMPT/k8s_agent, TOOL/get-pod-logs
```

安全模式开启后，聊天使用的用户身份来自 JWT subject，不再信任请求体里的 `userId`。

## 6. 工具审批链路

```text
普通用户调用 Agent
  -> 权限规则命中 ASK
  -> Agent 挂起并创建 PendingConfirmation
  -> 审批中心列出待处理调用
  -> 管理员逐工具批准/拒绝
  -> 以原申请人、原 Agent、原会话恢复执行
```

审批接口：

```text
GET  /api/tool-approvals
POST /api/tool-approvals/{confirmationId}/decision
```

审批人不能修改工具参数；参数来自待确认快照。

## 7. 前端

“平台管理”菜单最终为：

```text
用户 -> 角色 -> 工具审批 -> 权限规则
```

原“权限”菜单和页面删除，`/permissions` 兼容重定向到 `/roles`。

“角色”页面分两个只读切换区：

- 平台角色：来自 IAM，只读，显示只读/审批/管理者/超级管理员分类；
- 数据角色：Agent 本地 CRUD，可绑定用户及 11 类资源。

## 8. 验证结果

### 前端

```text
typecheck 通过
build     通过
tests     202 passed
```

### 后端

```text
compile   通过
package   通过
ChatStreamServiceTest           19 passed
ToolApprovalControllerTest       2 passed
PermissionRuleControllerTest     4 passed
ResourceAccessAuthorizerTest                       2 passed
DataRoleAccessServiceTest                          1 passed
```

### 真实普通用户资源范围

测试用户：

```text
perm_e2e_1796311008
```

绑定前：

```text
GET /api/agents                 200 []
GET /api/agents/k8s_agent       403
```

绑定临时数据角色后：

```text
GET /api/agents                 200 [k8s_agent]
POST /api/agents/k8s_agent/chat 200 text/event-stream
返回 OK，run 用户 ID 为 5
```

该数据角色包含 Agent、Prompt、ToolGroup、4 个 Tool、4 个 Skill 和 Middleware。
测试结束后临时用户与数据角色均已删除。

负向验证：

```text
仅授权 AGENT/k8s_agent
POST /api/agents/k8s_agent/chat
-> 403
-> 返回缺失的 PROMPT / SKILL / MIDDLEWARE / TOOL / TOOL_GROUP 清单
```

说明模型调用前确实执行了关联资源校验，不能仅凭 Agent 本体授权调用。

### 审批链路

`ToolApprovalControllerTest#ordinaryUserCallCanBeApprovedByAdministratorAndResume`
覆盖完整状态变化：

```text
ordinary-user 调用
-> WAITING
-> 审批中心读取 1 条待处理请求
-> 管理员批准
-> 原 session 继续输出
-> pending 清空
```

## 9. 已知边界

- 待审批确认仍保存在进程内，服务重启会丢失；
- 审批恢复结果当前显示在审批页面，原对话页不会自动接回结果；
- 数据角色的用户绑定在 Agent 本地维护，IAM 不保存这份关系；
- 平台角色由 IAM 维护，Agent 页面只读；
- 环境分组/实例等全局模板目前只做平台操作权限校验，未拆成独立数据角色资源。

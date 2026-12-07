# md-admin-platform RBAC 设计

> 状态：MVP 已实现（Personnel 管理端 + IAM 管理 API）
> 更新日期：2026-12-03
> 适用范围：`md-iam`、`md-security-webflux-spring-boot-starter`、各业务平台、
> 独立前端仓库 `md-platform-frontends/personnel-web` 的 `/personnel/` 管理页

> Agent 平台的平台角色与数据角色双层模型、资源范围过滤和 Agent 调用校验，
> 见 [`2026-12-03-agent-data-role-and-api-authorization.md`](../changelog/platform/2026-12-03-agent-data-role-and-api-authorization.md)。

## 1. 目标与边界

RBAC 负责回答两个问题：

1. 当前用户能否进入某个平台。
2. 当前用户能否执行某项平台能力或操作某个具体资源。

本方案不替代 Agent 的 `PermissionRule`：

- RBAC 管“人”能否维护 Agent、执行 Agent、审批工具调用。
- `PermissionRule` 管“Agent 执行工具时”是 `ALLOW / ASK / DENY`。
- 两者在管理员审批处汇合，但不合并成一套规则。

MVP 不建设用户组、组织树、数据权限表达式和角色继承。用户可拥有多个角色；角色权限取并集。

当前实现边界：

- Personnel 是全局用户与平台成员的唯一维护入口。
- 每个子平台可以维护自己的角色、权限目录和成员角色。
- Agent/Data 的业务接口仍需逐步补充权限码注解；RBAC 数据与管理 API 已就绪。
- Personnel 页面位于独立前端仓库 `md-platform-frontends/personnel-web`，复用门户登录态，
  不单独建设登录页；门户只保留登录和平台导航。

## 2. 授权层级

### 2.1 全局身份

`platform_user.role` 保留为全局身份：

- `SUPER_ADMIN`：跨平台管理员，可绕过业务资源授权。
- `ADMIN`：不能因为全局角色自动获得所有平台权限，仍需平台成员和平台角色。
- `VIEWER`：普通用户默认值。

### 2.2 平台成员

`user_platform` 表示用户属于哪些平台：

- 没有成员记录，不能进入该平台。
- 有成员记录，才允许签发该平台的 `platforms` claim。
- `user_platform.role` 是单角色兼容字段，不再是新 RBAC 的权威来源。

### 2.3 平台角色

角色使用 `iam_role`，按平台隔离：

```text
iam_role.platform = agent | data | personnel
iam_role.code      = AGENT_APPROVER
```

同一用户可以拥有多个平台角色。

### 2.4 平台权限

权限使用 `iam_permission`，权限码按业务域命名：

```text
agent:use
agent:manage
tool_group:manage
permission_rule:manage
approval:review
approval:manage
data:read
data:manage
personnel:read
personnel:manage
```

业务代码优先检查权限码：

```java
@PreAuthorize("hasAuthority('approval:review')")
```

只有平台粗分类或兼容旧代码才检查 `ROLE_*`。

### 2.5 资源级授权

平台权限是能力上限；具体 Agent、ToolGroup 的访问范围由业务平台自身维护。

Agent 平台新增：

```text
md_agent_role_resource_grant
  role_code      VARCHAR(64)
  resource_type  VARCHAR(32)   -- AGENT | TOOL_GROUP
  resource_key   VARCHAR(128)
  action         VARCHAR(32)   -- USE | MANAGE | APPROVE
  created_at_ms  BIGINT
  updated_at_ms  BIGINT
  UNIQUE(role_code, resource_type, resource_key, action)
```

判定规则：

```text
SUPER_ADMIN
  -> 允许

普通用户
  -> 平台权限通过
  -> 任一角色存在对应资源 action
  -> 允许
```

迁移期可用配置暂时关闭资源级过滤：

```yaml
agent-platform:
  resource-acl-enabled: false
```

权限模型稳定后默认开启。

## 3. 角色设计

### 3.1 Agent 平台

| 角色 | 权限 |
| --- | --- |
| `AGENT_USER` | `agent:use` |
| `AGENT_OPERATOR` | `agent:use`、`agent:manage`、`tool_group:manage`、`permission_rule:manage` |
| `AGENT_APPROVER` | `agent:use`、`approval:review` |
| `AGENT_ADMIN` | Agent 平台全部权限 |

示例：

```text
张三：AGENT_OPERATOR + AGENT_APPROVER
李四：AGENT_USER
王五：AGENT_ADMIN
```

### 3.2 Data 平台

| 角色 | 权限 |
| --- | --- |
| `DATA_VIEWER` | `data:read` |
| `DATA_OPERATOR` | `data:read`、`data:manage` |
| `DATA_ADMIN` | Data 平台全部权限 |

### 3.3 Personnel 平台

平台编码、页面路径、接口前缀和服务名统一使用 `personnel`：
`/personnel/`、`/personnel-platform/**`、`personnel-platform`。

| 角色 | 权限 |
| --- | --- |
| `PERSONNEL_USER` | `personnel:read` |
| `PERSONNEL_ADMIN` | Personnel 平台全部权限 |

## 4. 数据模型

沿用现有预留表：

```text
iam_role
iam_permission
user_role
role_permission
```

MVP 只增加审计和保护字段：

```sql
ALTER TABLE iam_role
    ADD COLUMN description VARCHAR(255) DEFAULT NULL,
    ADD COLUMN built_in TINYINT NOT NULL DEFAULT 0,
    ADD COLUMN updated_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP
        ON UPDATE CURRENT_TIMESTAMP;

ALTER TABLE iam_permission
    ADD COLUMN status TINYINT NOT NULL DEFAULT 1,
    ADD COLUMN built_in TINYINT NOT NULL DEFAULT 0,
    ADD COLUMN updated_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP
        ON UPDATE CURRENT_TIMESTAMP;

ALTER TABLE user_role
    ADD COLUMN created_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP;

ALTER TABLE role_permission
    ADD COLUMN created_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP;
```

`user_platform.role` 暂时保留：

1. 新逻辑写入多角色时，同时维护一个“主角色”投影。
2. JWT 切换完成并运行稳定后，再删除旧列。
3. 新代码不能只读取 `user_platform.role`。

## 5. JWT 契约

保留旧 claims，新增多角色和权限 claims：

```json
{
  "sub": "42",
  "preferred_username": "zhangsan",
  "display_name": "张三",
  "role": "VIEWER",
  "platforms": ["agent"],
  "platform_roles": {
    "agent": "AGENT_OPERATOR"
  },
  "platform_role_codes": {
    "agent": ["AGENT_OPERATOR", "AGENT_APPROVER"]
  },
  "platform_permissions": {
    "agent": ["agent:use", "agent:manage", "approval:review"]
  },
  "pv": 12
}
```

兼容策略：

- `platform_roles` 保留为主角色，供旧客户端和旧 starter 使用。
- `platform_role_codes` 是权威多角色列表。
- `platform_permissions` 是启用角色权限的并集。
- `pv` 继续用于权限变更后旧票失效。

权限版本失效规则：

- 用户角色增删：递增该用户 `permission_version`，写 `permission_event`。
- 平台成员变更：同样递增并写事件。
- 角色权限调整：找出所有关联用户，在事务内逐个递增并写事件。
- 网关在下一次快照刷新后拒绝旧 `pv`，当前刷新周期为 10 秒。

## 6. IAM API

### 6.1 角色与权限

```http
GET    /iam/permissions?platform=agent
POST   /iam/permissions
PUT    /iam/permissions/{id}
DELETE /iam/permissions/{id}

GET    /iam/roles?platform=agent
POST   /iam/roles
PUT    /iam/roles/{id}
DELETE /iam/roles/{id}
PUT    /iam/roles/{id}/permissions
```

约束：

- `SUPER_ADMIN` 可以维护全部平台。
- 普通平台管理员是否可维护角色由后续 `iam:role:manage` 权限控制。
- 内置角色和权限不可删除。
- 已分配角色不可直接删除，必须先解除用户绑定。

### 6.2 用户角色

```http
GET /user/users/{userId}/roles?platform=agent
PUT /user/users/{userId}/roles
DELETE /user/users/{userId}
```

删除用户会级联清理 IAM 内的身份绑定、平台成员、角色关系、刷新票、黑名单和权限事件；
禁止删除当前登录账号，普通 Personnel 管理员不能删除全局管理员。

```json
{
  "platform": "agent",
  "roleCodes": ["AGENT_OPERATOR", "AGENT_APPROVER"]
}
```

校验：

- 用户必须是该平台成员。
- 所有角色必须属于该平台。
- 角色必须启用。
- 更新用户角色与权限版本必须处于同一事务。

### 6.3 平台成员

```http
GET    /iam/members?platform=agent
GET    /iam/users/{userId}/access?platform=agent
POST   /user/users/{userId}/membership
PUT    /iam/members/{userId}/roles
DELETE /user/users/{userId}/membership/{platform}
```

新增成员时如果没有指定角色，会按平台写入默认基础角色：

- agent → `AGENT_USER`
- data → `DATA_VIEWER`
- personnel → `PERSONNEL_USER`

### 6.3 当前用户

`/api/auth/me` 返回：

```json
{
  "userId": "42",
  "username": "zhangsan",
  "role": "VIEWER",
  "platformRoles": {
    "agent": ["AGENT_OPERATOR", "AGENT_APPROVER"]
  },
  "platformPermissions": {
    "agent": ["agent:use", "agent:manage", "approval:review"]
  },
  "permissionVersion": 12
}
```

## 7. 持久化实现

`md-iam` 的数据访问统一使用 MyBatis-Plus：

- 表对应 `model/entity` 下的实体，主键使用 `IdType.AUTO`。
- 简单 CRUD 使用 `BaseMapper` + Lambda Wrapper。
- 成员角色/权限联表、权限版本快照等复杂查询集中在 `mapper/RbacQueryMapper` 等 Mapper。
- 角色、权限、成员关系与 `permission_event` 版本推进保持在同一数据库事务内。
- `md-iam` 源码不再直接使用 `JdbcTemplate`。

现有数据库升级前必须执行：

```text
docs/database/iam/migrations/2026-12-03__rbac_foundation.sql
```

迁移会补齐角色描述/内置标记、权限状态/内置标记、关联表审计时间和内置角色权限种子。

## 8. 安全 Starter

### 8.1 WebFlux

`md-security-webflux-spring-boot-starter` 已完成基础能力：

- `ReactiveJwtDecoder`
- `SecurityWebFilterChain`
- 全局角色、平台多角色、平台权限 authority 映射
- 响应式 `@CurrentUser`
- 响应式 `@PreAuthorize`
- `md.security.enabled=false` 全放行

### 8.2 WebFlux 接入约束

业务平台统一使用 `md-security-webflux-spring-boot-starter`：

- 读取 `platform_role_codes`
- 读取 `platform_permissions`
- `CurrentUserView` 包含多角色与权限
- 启用响应式方法级安全

后端不再保留 MVC security starter、`spring-webmvc`、Tomcat Servlet 容器或 Servlet API。
所有接口返回 `Mono` / `Flux`；JDBC 等阻塞调用必须切换到 `Schedulers.boundedElastic()`。
根 POM 使用 Maven Enforcer 阻止这些 MVC/Servlet 依赖被重新引入。

## 9. 服务端强制校验

请求链路：

```text
JWT 认证
  -> 平台成员粗准入（网关）
  -> 平台能力权限（业务服务 @PreAuthorize）
  -> 资源级授权（业务服务）
```

前端菜单和按钮隐藏只用于体验，不能作为授权依据。

Agent 控制面建议：

| API | 权限 |
| --- | --- |
| Agent 列表、详情、对话 | `agent:use` |
| Agent CRUD、发布、重载 | `agent:manage` |
| ToolGroup 维护 | `tool_group:manage` |
| PermissionRule 维护 | `permission_rule:manage` |
| 审批列表与决定 | `approval:review` |
| 审批策略维护 | `approval:manage` |

身份改造：

- Console API 的 `userId` 从 JWT `sub` 获取。
- `X-Operator` 只作为开发兼容输入；开启安全后必须忽略并由 JWT 覆盖。
- 机器人、定时任务和工作流服务入口使用独立服务认证，不能冒充普通用户 JWT。

## 10. 管理员审批

`PermissionRule` 的 `ASK` 增加审批策略：

```text
approval_mode       SELF | ADMIN
required_permission approval:review
```

仅对 `ASK` 生效。

持久化工单：

```text
md_approval_ticket
  ticket_id
  agent_name
  run_id
  session_id
  requester_user_id
  status
  tool_calls_json
  approval_mode
  required_permission
  expires_at
  created_at
  updated_at

md_approval_decision
  ticket_id
  approver_user_id
  approved
  comment
  created_at
```

流程：

```text
工具命中 ASK(ADMIN)
  -> 创建 approval ticket
  -> Chat 返回 approval_pending，状态 WAITING
  -> APPROVER 在审批页面处理
  -> 原申请人轮询/收到通知
  -> 原申请人恢复 session
  -> 工具使用工单快照执行
```

审批必须同时满足：

- 工单未过期且状态为 `PENDING`。
- 审批人拥有 `approval:review`。
- 审批人拥有目标 Agent 的 `APPROVE` 资源授权，`SUPER_ADMIN` 除外。
- 默认禁止申请人审批自己的工单。
- 审批决定使用数据库条件更新，防止重复审批。
- 工具执行身份仍是原申请人，不是审批人。

## 11. 迁移步骤

### Phase 1：IAM RBAC 数据与 API（已完成 MVP）

1. 扩展 RBAC 表审计字段。
2. 增加内置角色、权限和 `role_permission` 种子。
3. 从 `user_platform.role` 迁移到 `user_role`。
4. 实现角色、权限和用户角色 API。
5. 补充事务、版本递增和审计测试。

### Phase 2：JWT 与安全 Starter（已完成）

1. JWT 增加 `platform_role_codes`、`platform_permissions`。
2. `/api/auth/me` 返回多角色与权限。
3. 更新 WebFlux security starter。
4. 验证网关粗准入、平台细授权和旧票失效。

### Phase 3：业务平台接入（进行中）

1. Agent 开启 `md.security.enabled=true`。
2. Console API 改用 JWT 身份。
3. 增加接口权限注解。
4. 前端根据当前权限隐藏操作入口。
5. Data 平台迁移到新 claims 后同步接入。

### Phase 4：资源级授权

1. 建 `md_agent_role_resource_grant`。
2. 增加资源授权维护 API 和页面。
3. Agent 使用、维护、审批按资源 action 校验。

### Phase 5：管理员审批

1. PermissionRule 增加审批策略。
2. 持久化审批工单和决策。
3. 实现审批列表、详情、通过、拒绝和恢复执行。
4. 增加审批页面及审计。

## 12. 管理端页面

独立 Personnel 前端 `md-platform-frontends/personnel-web` 提供：

- `/personnel/users`：用户 CRUD、密码重置、平台成员和角色分配。
- `/personnel/roles`：当前平台角色 CRUD 与权限组合。
- `/personnel/permissions`：当前平台权限目录 CRUD。
- 顶部平台切换器支持 `personnel / agent / data`。

页面复用统一登录、访问票刷新和中止会话逻辑，不新增独立登录。

## 13. 验收标准

- 用户可在同一平台拥有多个角色。
- 删除角色、调整角色权限后，旧 JWT 在下一次 `pv` 刷新后失效。
- 所有后端服务均使用 WebFlux，并对同一 JWT 生成相同 authority。
- Agent 管理接口在无权限时返回 403。
- Agent 对话身份来自 JWT，不再信任请求体用户 ID。
- `AGENT_APPROVER` 能处理被授权 Agent 的审批。
- 普通用户不能审批自己的管理员审批工单。
- 服务重启后审批工单仍存在。
- Agent 工具执行结果仍按原申请人的会话恢复。

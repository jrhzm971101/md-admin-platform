# Agent 平台资源共享读取与数据使用授权

日期：2026-12-12

## 1. 问题现象与根因

`liuwei` 等非资源创建人登录 Agent 平台后，看不到已有 Agent、Prompt、Skill、Tool、Middleware 等资源。

根因不是前端渲染，而是后端同时存在两层资源过滤：

1. 列表查询按 `created_by` 或数据角色授权 key 过滤；
2. 详情和运行接口通过 `requireResource()` 再校验一次资源 owner/数据角色。

因此，用户即使已经拥有 Agent 平台准入和 `agent:use`，仍会被资源 owner 条件挡在列表和详情之外。

## 2. 最终权限模型

权限拆成三个独立问题：

| 层级 | 判断内容 | 数据来源 | 是否按创建人隔离 |
|---|---|---|---|
| 平台准入 | 能否进入 Agent 平台、能否执行某类 API 操作 | IAM JWT 的 `platforms`、`platform_permissions.agent` | 否 |
| 资源共享读取 | 能否查看资源列表、详情、版本、配置 | Agent 平台资源表 | 否 |
| 数据使用/修改 | 能否使用或修改某个具体资源 | 创建人、`md_role_user + md_role_permission`、管理员身份 | 是 |

一句话规则：

> 平台用户都能看到资源；资源是否可以使用，由数据权限决定；资源是否可以修改，由创建人、显式授权的数据角色或管理员决定。

## 3. 资源读取规则

以下资源不再按 `created_by` 或数据角色过滤：

- Agent
- Prompt
- Skill
- MCP
- Model
- Tool
- Middleware
- ToolGroup
- Workflow
- Channel
- Environment
- Schedule
- Workspace 中可选择的 Agent 与配置文件
- RAG 文档列表、详情、分段和检索

列表和详情只受“是否具备 Agent 平台访问资格”约束，不要求当前用户是资源创建人。

## 4. 资源使用规则

读取资源不等于允许执行。真正使用资源时仍校验数据权限：

- Agent 对话、确认、运行状态和取消入口校验 `agent:use`；
- Agent 调用会递归校验 Agent 本身及全部依赖资源：
  - Prompt
  - 主模型与 fallback 模型
  - Skill
  - MCP
  - Tool
  - ToolGroup 及其成员 Tool
  - Middleware
  - Environment
  - SubAgent 及其依赖
- Workflow 运行、Model 连接测试、Evaluation 目标和 judge model 继续按具体资源授权；
- Schedule 手工运行同时校验 Schedule 和其绑定的 Agent；
- RAG 检索使用平台 `agent:use`，文档维护仍按 owner 或管理员判断。

工具目录允许所有平台用户查看，但没有数据角色授权的 Tool/Middleware 不能通过 Agent 执行。

## 5. 资源修改规则

写操作继续使用资源级授权：

```text
ADMIN / SUPER_ADMIN / agent:manage
    -> 全量读写

资源创建人
    -> 可修改自己的资源

数据角色显式授权
    -> 可修改对应资源

其他平台用户
    -> 只读
```

创建、修改、删除、发布、回滚、重载、启用、暂停、工作区写入等接口保留资源级校验。

## 6. 管理员规则

以下身份被视为 Agent 平台特权用户：

- JWT 全局角色为 `ADMIN`；
- JWT 全局角色为 `SUPER_ADMIN`；
- `platform_permissions.agent` 包含 `agent:manage`；
- 本地安全关闭模式。

特权用户不要求额外数据角色授权，可直接读取、使用和修改全部资源。平台权限注解统一通过
`ResourceAccessAuthorizer.hasPlatformPermission()` 调用服务层判断，避免全局 ADMIN 因 JWT 中没有重复的
`agent:use`/`agent:manage` authority 而被方法级注解误拒绝。

## 7. 实现位置

核心判定：

- `DataRoleAccessService.isPrivileged()`
- `DataRoleAccessService.canAccess()`
- `DataRoleAccessService.requireAgentInvocation()`
- `DataRoleAccessService.requireDefinitionResources()`
- `ResourceAccessAuthorizer.hasPlatformPermission()`

去除读取侧 owner/数据角色过滤的主要模块：

- AgentAdminServiceImpl
- PromptAdminServiceImpl
- SkillAdminServiceImpl
- McpAdminServiceImpl
- MiddlewareQueryServiceImpl
- ModelAdminService
- ToolGroupAdminService
- WorkflowController
- ChannelController
- EnvironmentController / EnvironmentAdminService
- ScheduleController / ScheduleAdminService
- WorkspaceController / WorkspaceConfigService

## 8. 验收用例

| ID | 场景 | 预期 |
|---|---|---|
| READ-01 | `liuwei` 登录后打开 Agent、Prompt、Skill、Tool、Middleware、MCP、Model、ToolGroup、Workflow、Environment、Schedule | 均显示平台全量资源 |
| READ-02 | `liuwei` 打开任意资源详情和版本 | 可以读取 |
| USE-01 | 数据角色只授予 Agent 本身，未授予 Prompt/Model/Tool 等依赖 | Agent 可以看见，但不能调用，返回缺失资源 |
| USE-02 | 数据角色授予 Agent 调用链的全部资源 | Agent 可以正常对话和执行工具 |
| USE-03 | 数据角色未授予某个 Middleware/Tool | Agent 可以查看该资源定义，但执行时被拒绝 |
| WRITE-01 | 非创建人、无授权用户尝试修改资源 | 返回 403 |
| WRITE-02 | 创建人修改自己的资源 | 允许 |
| WRITE-03 | 数据角色显式授权用户修改对应资源 | 允许 |
| ADMIN-01 | ADMIN、SUPER_ADMIN、`agent:manage` 用户读取和修改任意资源 | 允许 |

## 9. 验证记录

```text
mvn -pl agent-platform/md-agent-bootstrap -am -DskipTests compile
BUILD SUCCESS

mvn -pl agent-platform/md-agent-bootstrap -am -DskipTests test-compile
BUILD SUCCESS

mvn -pl agent-platform/md-agent-server -am \
  -Dtest=DataRoleAccessServiceTest \
  -Dsurefire.failIfNoSpecifiedTests=false test
Tests run: 4, Failures: 0, Errors: 0

mvn -pl agent-platform/md-agent-bootstrap -am \
  -Dtest=ResourceAccessAuthorizerTest,DataRoleAccessServiceTest \
  -Dsurefire.failIfNoSpecifiedTests=false test
Tests run: 7, Failures: 0, Errors: 0
```

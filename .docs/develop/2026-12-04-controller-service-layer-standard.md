# 2026-12-04 Controller / Service 分层规范

## 目标

统一后端分层，避免 Controller 变成业务编排层：

```text
Controller
  -> Application Service Interface
  -> Application Service Impl
  -> Domain Service / Store / Runtime Components
```

## Controller 约束

Controller 只允许负责：

- HTTP 路由、HTTP Method 和请求/响应 DTO；
- `@PreAuthorize` 等接口级安全声明；
- 调用 Application Service 接口；
- 简单响应映射和响应式类型转换。

Controller 禁止：

- 直接注入 `ControlPlaneStore`、Mapper 或运行期组件；
- 执行业务校验、引用完整性检查、权限过滤；
- 组装列表投影对象；
- 编写发布、回滚、删除保护等业务顺序；
- 用 `subscribeOn(boundedElastic)` 裹住大段业务代码。

## Service 约束

- Controller 依赖接口，不依赖具体实现；
- 业务逻辑统一放在 `*ServiceImpl`；
- Service Interface 表达用例，不暴露 Store、Mapper 等实现细节；
- 阻塞调用、线程调度、授权过滤、校验和跨组件编排属于实现类；
- 可预期业务失败抛领域异常，由 `@RestControllerAdvice` 翻译 HTTP 状态；
- Controller 不根据多个内部调用结果自行拼业务分支。

## 第一轮落地

已完成 `AgentController`：

- Controller 只保留路由、`@PreAuthorize` 和响应映射；
- 新增 `AgentAdminService`；
- 新增 `AgentAdminServiceImpl`，承接：
  - 列表授权过滤；
  - 可用工具过滤；
  - 详情不存在处理；
  - 创建冲突；
  - 保存时路径名称强制对齐；
  - 删除时父子 Agent / 工作流引用保护；
  - 发布、回滚、重载；
  - `boundedElastic` 线程调度。
- 新增 `AgentAdminException`，由 `ControlPlaneExceptionHandler` 统一翻译 404 / 409；
- `AgentRow` 从 Controller 内嵌类型迁到服务层投影 `AgentRowView`。

## 第二轮落地：ResourceController 拆分

原 `ResourceController` 同时管理 Prompt、Skill、MCP 和 Middleware，并直接依赖
Store、授权服务和发布服务。现已拆分：

| Controller | Service 接口 | ServiceImpl |
|---|---|---|
| `PromptController` | `PromptAdminService` | `PromptAdminServiceImpl` |
| `SkillController` | `SkillAdminService` | `SkillAdminServiceImpl` |
| `McpController` | `McpAdminService` | `McpAdminServiceImpl` |
| `MiddlewareController` | `MiddlewareQueryService` | `MiddlewareQueryServiceImpl` |

共同生命周期抽到：

- `ResourceLifecycleService`
- `ResourceLifecycleServiceImpl`

共同流程包括存在性检查、Agent 引用保护、发布、版本查询和回滚。HTTP URL 保持不变：
`/api/resources/prompts/**`、`/skills/**`、`/mcp/**`、`/middleware/**`。

## 全量 Controller 审计

已符合本次接口 / 实现分层要求：

| Controller | 当前依赖 |
|---|---|
| `AgentController` | `AgentAdminService` |
| `PromptController` | `PromptAdminService` |
| `SkillController` | `SkillAdminService` |
| `McpController` | `McpAdminService` |
| `MiddlewareController` | `MiddlewareQueryService` |

仍待迁移。以下 Controller 虽已部分委派，但依赖具体 `@Service` 类，或仍包含响应分支和业务编排：

| Controller | 主要问题 |
|---|---|
| `DataRoleController` | 依赖具体 `DataRoleAdminService`；404/409/400 分支在 Controller |
| `ToolGroupController` | 依赖具体服务；直接在 Controller 做资源授权过滤和删除存在性检查 |
| `PermissionRuleController` | 依赖具体服务；规则变更后的 reload 编排仍在 Controller |
| `OverviewController` | 依赖具体 `OverviewService`；阻塞线程调度在 Controller |
| `SessionController` | 依赖具体服务；阻塞线程调度在 Controller |
| `StateStoreController` | 依赖具体服务；部分响应映射和调度在 Controller |
| `WorkspaceController` | 需改为接口依赖并移除 Controller 中的业务分支 |

仍存在明显业务或基础设施耦合：

| Controller | 直接耦合 |
|---|---|
| `ChannelController` | Store、授权服务、ChannelRuntime、类型注册表、Validator |
| `EnvironmentController` | EnvironmentStore、授权服务、EnvironmentCatalog |
| `ModelController` | ControlPlaneStore、授权服务、发布服务、ModelAdminService |
| `WorkflowController` | Store、授权服务、发布服务、WorkflowEngine |
| `WorkflowRunController` | WorkflowEngine、运行记录 Store |
| `GatewayController` | GatewaySettingsStore、ChannelRuntime、ManagedGateway |
| `AgentChatController` | 具体 `ChatStreamService`、授权服务、SSE 映射和消息校验 |
| `ToolApprovalController` | 具体 `ChatStreamService`，且直接依赖另一个 Controller |
| `AgentPermissionController` | Resolver、RuleContextCompiler |
| `AgentTraceController` | TraceRegistry、事件流和响应分页逻辑 |

Webhook Controller 属于外部协议适配层，但其中的命令编排仍需下沉到应用服务。

## 分层约定补充

`ControlPlaneStore` 是本项目已有的 Repository 接口，`MyBatisControlPlaneStore` 才是
MyBatis 实现并组合各 Mapper。因此允许链路为：

```text
Controller
  -> Service Interface
  -> ServiceImpl
  -> Repository Interface
  -> MyBatis Repository
  -> Mapper
```

不要求 ServiceImpl 绕过 Repository 直接调用 Mapper，因为跨多表事务、版本快照和热装配
等复杂持久化语义已经收敛在 `ControlPlaneStore` 中。

## 后续迁移顺序

1. `DataRoleController`、`ToolGroupController`、`PermissionRuleController`。
2. `OverviewController`、`SessionController`、`StateStoreController`、`WorkspaceController`。
3. `ModelController`、`EnvironmentController`。
4. `ChannelController`、`GatewayController`。
5. `WorkflowController`、`WorkflowRunController`。
6. `AgentChatController`：保留 SSE 协议适配，消息校验、会话身份和确认映射下沉。
7. `ToolApprovalController`、`AgentPermissionController`、`AgentTraceController`。

每一轮迁移都必须保持现有 HTTP 路径、JSON 字段、状态码和权限注解不变。

## 第一轮验证

- `mvn -pl md-agent-bootstrap -am -DskipTests compile`：通过。
- `AgentAdminServiceImplTest`：4 项通过，覆盖资源过滤、详情 404、删除引用冲突和创建冲突。
- Agent 后端重新打包并启动成功。
- 经 Gateway 请求 `GET /agent-platform/api/agents`：200，返回 15 条 Agent。
- 经 Gateway请求不存在的 Agent 详情：404，响应契约保持。

第二轮验证：

- `ResourceLifecycleServiceImplTest`：3 项通过。
- `AgentAdminServiceImplTest` + Resource 生命周期测试共 7 项通过。
- `mvn -pl md-agent-bootstrap -am -DskipTests compile`：通过。
- Agent 后端重新打包并启动成功。
- 经 Gateway 验证 `/api/resources/prompts`、`/skills`、`/mcp`、
  `/middleware/catalog`、`/middleware` 全部返回 200，原 URL 契约保持不变。

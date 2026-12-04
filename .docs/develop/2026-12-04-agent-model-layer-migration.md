# 2026-12-04 Agent 模型层统一迁移

## 目标

`md-agent-model` 成为 Agent 平台唯一的实体、数据库行模型、请求体和返回体所在地，
业务模块只保留服务、Mapper、运行时编排和协议适配。

当前 model 模块共 128 个 Java 类型。

依赖方向：

```text
md-agent-bootstrap
  -> md-agent-server
  -> md-agent-model
```

`md-agent-model` 不允许反向依赖 bootstrap 或 server。

## 目录规范

```text
com.md.agentplatform.model
├── agent/{entity,model,request,response}
├── resource/{entity,model,request,response}
├── channel/{entity,model,request,response}
├── environment/{entity,request,response}
├── dataaccess/{entity,model,request,response}
├── permission/{entity,model,request,response}
├── toolgroup/{entity,model,request,response}
├── workflow/{entity,model,request,response}
├── trace/{entity,model,response}
├── chat/{request,response}
├── session/response
├── state/response
├── overview/response
├── workspace/response
├── alert/request
└── common/{exception,persistence,request}
```

职责约定：

- `entity`：数据库表行模型，包含 MyBatis-Plus/Jackson 持久化注解。
- `request`：Controller 入参实体。
- `response`：Controller 返回体和列表投影。
- `model`：跨层领域值对象、快照、枚举和稳定结构。
- 运行时对象如果没有序列化或持久化职责，继续留在 server，例如：
  - `PendingConfirmation`
  - `CompiledAgentPermission`
  - `McpServerBinding`
  - `ToolGroupRuntimeConfig`

## 本次迁移

- 36 个数据库 `*Entity` 全部迁入 model。
- `GovernedRow` 迁入 `model.common.persistence`。
- `ControlPlaneValidationException` 迁入 `model.common.exception`。
- Agent、Resource、Channel、Environment、DataRole、Permission、ToolGroup、
  Workflow、Trace、Session、State、Overview、Workspace 的请求和返回模型迁入 model。
- Controller 内嵌的请求和返回 `record` 已全部提取，Controller 内不再声明 model 类型。
- `AgentDefinition`、`WorkflowSpec`、`AgentTraceRun`、`AgentTraceEvent` 等稳定领域结构迁入 model。
- `md-agent-model` 增加 Lombok 与 MyBatis-Plus annotation/extension 依赖，以支持独立数据库实体。

## 验证

- `mvn -pl md-agent-model -am -DskipTests compile`：通过，model 独立编译。
- `mvn -pl md-agent-bootstrap -am -DskipTests compile`：全后端编译通过。
- `mvn -pl md-agent-bootstrap -am -DskipTests test-compile`：全部测试源码编译通过。
- 关键回归测试：AgentAdmin、ResourceLifecycle、ToolApproval、PermissionRule、
  Environment、GatewayRuntime、TraceEntityMapping、WorkflowEngine 共 51 项通过。
- Agent 服务重新打包并启动成功。
- 经 Gateway 验证 Agent、Prompt、Skill、MCP、ToolGroup、DataRole、Environment、
  Workflow、Channel、Trace 列表接口全部返回 200，模型迁移未改变外部 JSON 契约。

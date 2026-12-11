# Agent 项目快速代码 Review 顺序

> 日期：2026-12-11
>
> 目标：用最短路径理解每个功能从入口到持久化的真实实现，并建立可用于面试复述的代码地图。
>
> 基线：`7712304 feat(agent): add RAG evaluation workflow and trace context` 及其之后的学习文档。

## 1. 阅读方法

不要从 Maven 模块目录或包名顺序开始读。每个功能统一采用下面的顺序：

```text
Controller / 入口
  → Service / 执行器
  → 核心策略或状态机
  → Store / 外部适配器
  → 测试
```

每读一个文件只回答四个问题：

1. 它接收什么输入，输出什么结果？
2. 它调用了谁，不能直接访问谁？
3. 它修改了哪些状态或持久化数据？
4. 它在哪里失败，失败后由谁收口？

`ConfigurableAgentBuilder`、`ChatStreamService`、`WorkflowEngine` 等大文件不要从头读到尾。先定位类注释和 `buildXxx / applyXxx / execute / resume` 等方法，再沿方法调用跳转。

## 2. 全局主线

先用约 40–60 分钟建立完整主干：

```text
AgentController
  → AgentAdminServiceImpl
  → AgentDefinitionResolver
  → AgentManager
  → ConfigurableAgentBuilder

AgentChatController
  → ChatStreamService
  → AgentManager.stream()
  → ReActAgent / HarnessAgent

AgentRunCoordinator
  → AgentRunExecutionStore

AgentRunTraceMiddleware
  → AgentTraceRegistry
  → TraceStore
```

必须记住的核心装配链：

```text
ControlPlaneStore.loadAgentBundle()
  → AgentDefinitionResolver
  → AgentDefinition
  → ConfigurableAgentBuilder
  → ReActAgent 或 HarnessAgent
  → AgentManager 缓存
```

必须记住的核心执行链：

```text
HTTP / 定时任务 / 工作流 / 渠道
  → AgentManager.stream()
  → AgentRunCoordinator 抢占会话租约
  → Agent 中间件
  → 模型 / 工具 / Sandbox
  → Trace
  → 释放租约与输出终态
```

## 3. Agent 定义与装配

**目标**：理解数据库定义如何变成可执行的 Agent 实例。

**预计时间**：20–30 分钟。

| 顺序 | 文件 | 作用 | 重点 |
| ---: | --- | --- | --- |
| 1 | `agent-platform/md-agent-bootstrap/.../controller/agent/AgentController.java` | Agent 治理 HTTP 入口 | 创建、保存、发布、回滚和重载 |
| 2 | `agent-platform/md-agent-server/.../agent/AgentAdminServiceImpl.java` | Agent 管理用例层 | 校验、授权、引用保护和发布编排 |
| 3 | `agent-platform/md-agent-server/.../controlplane/ControlPlaneValidator.java` | 控制面定义校验 | 哪些字段组合非法 |
| 4 | `agent-platform/md-agent-server/.../controlplane/ControlPlanePublishService.java` | 发布和版本管理 | 发布快照、资源版本、热重载 |
| 5 | `agent-platform/md-agent-server/.../agent/AgentDefinitionResolver.java` | 数据库行束转 `AgentDefinition` | Runtime、Memory、Workspace、工具和子 Agent 如何映射 |
| 6 | `agent-platform/md-agent-server/.../agent/AgentManager.java` | 运行实例注册表和唯一执行入口 | `create / reload / stream` |
| 7 | `agent-platform/md-agent-server/.../agent/ConfigurableAgentBuilder.java` | ReAct / Harness 唯一装配入口 | 先看 `build()`、`buildReact()`、`buildHarness()` |
| 8 | `agent-platform/md-agent-model/.../agent/model/AgentDefinitionBundle.java` | 控制面完整定义束 | 定义由哪些表片段组成 |
| 9 | `agent-platform/md-agent-model/.../agent/model/AgentDefinition.java` | Builder 的 typed 输入 | 不需要逐个字段背，按功能回看 |

**阅读结论**

- 控制面存的是定义，不是运行实例。
- Resolver 是“表结构 → Builder 参数”的唯一转换点。
- AgentManager 缓存装配后的实例，所有运行入口最终都调用 `stream()`。
- Builder 装配失败应保留旧实例，不能用半成品覆盖运行中版本。

## 4. Agent Chat 与 SSE

**目标**：理解一次页面对话如何变成模型事件流。

**预计时间**：20–30 分钟。

| 顺序 | 文件 | 作用 | 重点 |
| ---: | --- | --- | --- |
| 1 | `agent-platform/md-agent-bootstrap/.../controller/chat/AgentChatController.java` | Chat / Confirm HTTP 入口 | SSE 帧格式、心跳、错误响应和权限 |
| 2 | `agent-platform/md-agent-model/.../chat/request/ChatRequest.java` | 对话请求模型 | message、sessionId、userId |
| 3 | `agent-platform/md-agent-model/.../chat/response/ChatStreamEvent.java` | 领域级流式事件 | run、delta、tool、confirm、error、done |
| 4 | `agent-platform/md-agent-server/.../chat/ChatStreamService.java` | 对话业务编排核心 | 先看 `chat()`、`execute()`，再看 `evaluate()` 和 `confirm()` |
| 5 | `agent-platform/md-agent-server/.../agent/AgentManager.java` | 统一执行入口 | `stream()` 外层租约和异常中断 |
| 6 | `.../src/test/.../controller/chat/AgentChatControllerTest.java` | HTTP/SSE 契约 | 首帧、末帧和心跳的约定 |
| 7 | `.../src/test/.../chat/ChatStreamServiceTest.java` | 对话业务行为 | 取消、异常、身份和 Trace 来源 |

**阅读结论**

- Controller 只处理协议、参数和权限，不执行 Agent。
- ChatStreamService 负责领域事件转换、确认请求持久化和状态收口。
- SSE 一定以 `done` 或 `error + done` 结束；执行链路订阅流不是这个语义。
- `evaluate()` 复用同一条执行链，但来源标记为 `evaluation`，会话隔离。

## 5. Run 状态机、租约和取消

**目标**：理解平台如何防止同一会话并发执行，并在服务异常时回收执行权。

**预计时间**：25–35 分钟。

| 顺序 | 文件 | 作用 | 重点 |
| ---: | --- | --- | --- |
| 1 | `agent-platform/md-agent-bootstrap/.../controller/chat/AgentRunController.java` | Run 查询和取消入口 | HTTP 状态与权限 |
| 2 | `agent-platform/md-agent-server/.../runtime/AgentRunExecutionStatus.java` | 平台执行状态机 | `RUNNING / WAITING_APPROVAL / CANCEL_REQUESTED / ...` |
| 3 | `agent-platform/md-agent-server/.../runtime/AgentRunExecutionStore.java` | 执行状态存储契约 | acquire、renew、cancel、done、failed |
| 4 | `agent-platform/md-agent-server/.../runtime/MyBatisAgentRunExecutionStore.java` | MySQL 实现 | 唯一键、条件更新和租约回收 |
| 5 | `agent-platform/md-agent-server/.../runtime/AgentRunCoordinator.java` | 运行协调器 | `usingWhen`、心跳、取消轮询和收尾时序 |
| 6 | `agent-platform/md-agent-server/.../runtime/AgentRunCancellationService.java` | 取消命令入口 | 谁可以取消、幂等和状态校验 |
| 7 | `agent-platform/md-agent-server/.../agent/AgentManager.java` | 协调器接入点 | `stream()` 如何获得租约并中断 Agent |
| 8 | `.../src/test/.../runtime/AgentRunCoordinatorTest.java` | 并发和租约行为 | 竞争、续租和取消 |
| 9 | `.../src/test/.../runtime/MyBatisAgentRunExecutionStoreTest.java` | SQL 状态迁移 | 条件更新和过期接管 |

**阅读结论**

- Trace 状态与执行状态是两套词表：Trace 可以丢或异步，执行状态必须同步准确。
- 租约解决“某个 Pod 挂了以后谁能接管”，唯一键解决同会话竞争。
- 取消先进入 `CANCEL_REQUESTED`，执行方确认退出后才进入 `CANCELLED`。
- 收尾必须等数据库状态更新完成后，才向调用方传播流结束。

## 6. 上下文管理

**目标**：理解配置如何解析成最终策略，以及在 REACT / HARNESS 中如何生效。

**预计时间**：35–45 分钟。

先读文档：

1. `docs/architecture/context-management.md`
2. `docs/architecture/context-state-and-workspace.md`

再按代码顺序阅读：

| 顺序 | 文件 | 作用 | 重点 |
| ---: | --- | --- | --- |
| 1 | `agent-platform/md-agent-model/.../agent/entity/AgentRuntimeEntity.java` | 通用上下文配置存储 | `contextPolicyMode`、预算和辅助模型 |
| 2 | `agent-platform/md-agent-model/.../agent/entity/AgentMemoryEntity.java` | HARNESS 压缩、记忆和驱逐配置 | 先把字段分成三组，不逐字段背 |
| 3 | `agent-platform/md-agent-server/.../agent/AgentDefinitionResolver.java` | 配置行转定义 | `applyRuntime()`、`applyMemory()` |
| 4 | `agent-platform/md-agent-server/.../agent/ContextPolicyResolver.java` | 最终有效策略的唯一出口 | 优先级、OFF 安全回退和 `EffectiveContextPolicy` |
| 5 | `agent-platform/md-agent-server/.../agent/ConfigurableAgentBuilder.java` | 将策略翻译成框架参数 | 只读 `contextPolicyOf()`、`buildReact()`、`buildHarness()` 和 `applyTuning()` |
| 6 | `agent-platform/md-agent-server/.../agent/middleware/ReactContextGuardMiddleware.java` | REACT 上下文硬边界 | 估算、裁剪、state 同步和 overflow 重试 |
| 7 | `agent-platform/md-agent-server/.../agent/middleware/ReactContextOverflowException.java` | 上下文溢出异常 | 最终明确的失败语义 |
| 8 | `agent-platform/md-agent-server/.../agent/middleware/ContextTelemetry.java` | 守卫到 Trace 的指标交接 | 为什么用 RuntimeContext，不用全局状态 |
| 9 | `agent-platform/md-agent-server/.../agent/middleware/AgentRunTraceMiddleware.java` | 把上下文指标写入调用链 | `Payload.metrics` |
| 10 | `.../src/test/.../agent/middleware/ReactContextGuardMiddlewareTest.java` | 裁剪行为验收 | 工具配对、旧轮次、超长文本和重试 |
| 11 | `.../src/test/.../agent/ContextPolicyResolverTest.java` | 优先级测试 | DEFAULT / CUSTOM / OFF |

**阅读结论**

```text
REACT：只保证上下文有界，不生成长期记忆。
HARNESS：由框架负责压缩、记忆和工具结果驱逐。
Resolver：决定最终策略。
Builder：只负责把策略装配进框架。
匹配顺序：本次输入和持久化 state 必须同时更新。
```

## 7. 工具、平台权限和运行期权限

**目标**：区分接口权限、资源权限和工具运行期 allow / ask / deny。

**预计时间**：30–40 分钟。

| 顺序 | 文件 | 作用 | 重点 |
| ---: | --- | --- | --- |
| 1 | `agent-platform/md-agent-bootstrap/.../controller/permission/PermissionRuleController.java` | 运行期权限规则 API | allow / ask / deny 的配置入口 |
| 2 | `agent-platform/md-agent-server/.../dataaccess/DataRoleAccessService.java` | 平台权限 + 数据角色统一判定 | `agent:use` 与资源 key 的区别 |
| 3 | `agent-platform/md-agent-server/.../agent/PlatformTool.java` | 工具发现标记 | 哪些 Bean 才进入平台治理 |
| 4 | `agent-platform/md-agent-server/.../agent/ToolCatalog.java` | 工具目录 | Bean 名、工具名、参数和工具组的统一身份 |
| 5 | `agent-platform/md-agent-server/.../tool/rag/RagIntelligentRetrievalTool.java` | 一个具体工具样例 | `@Tool`、`RuntimeContext` 注入和工具返回值 |
| 6 | `agent-platform/md-agent-server/.../agent/AgentDefinitionResolver.java` | 工具绑定解析 | `applyRef()`、`applyToolGroups()` |
| 7 | `agent-platform/md-agent-server/.../agent/ConfigurableAgentBuilder.java` | 工具注册与授权包装 | 定位 `buildToolkit()`、`validateTools()` |
| 8 | `agent-platform/md-agent-server/.../permission/RuleContextCompiler.java` | 数据库规则编译为权限上下文 | 工具、工具组和模式的合并 |
| 9 | `agent-platform/md-agent-server/.../agent/PermissionAwareTool.java` | 参数级规则匹配包装 | `ruleContent` 如何匹配工具输入 |
| 10 | `agent-platform/md-agent-server/.../permission/RuleContentMatcher.java` | 确定性表达式匹配 | 高风险工具参数如何判断 |
| 11 | `.../src/test/.../agent/PermissionAwareToolTest.java` | 权限包装测试 | 调用不被包装逻辑破坏 |
| 12 | `.../src/test/.../permission/RuleContextCompilerTest.java` | 规则编译测试 | allow / ask / deny |

**阅读结论**

- JWT / 平台权限控制“能不能使用某类接口”。
- 数据角色控制“能不能访问某个 Agent、模型、工具等资源”。
- PermissionRule 控制 Agent 运行中某次工具调用是否放行、询问或拒绝。
- 工具目录把页面选择、数据库绑定和运行期 Tool 名统一到同一身份口径。

## 8. HITL 人工确认

**目标**：理解工具审批为什么能跨请求、跨服务重启恢复。

**预计时间**：20 分钟。

| 顺序 | 文件 | 作用 | 重点 |
| ---: | --- | --- | --- |
| 1 | `agent-platform/md-agent-bootstrap/.../controller/chat/ToolApprovalController.java` | 审批中心入口 | 列表、决定和 SSE 恢复 |
| 2 | `agent-platform/md-agent-server/.../chat/PendingConfirmation.java` | 待审批快照 | 原始 Agent、用户、会话、run 和工具参数 |
| 3 | `agent-platform/md-agent-server/.../chat/PendingConfirmationStore.java` | 待审批存储接口 | create、take 和过期 |
| 4 | `agent-platform/md-agent-server/.../chat/MyBatisPendingConfirmationStore.java` | MySQL 实现 | 原子消费和过期清理 |
| 5 | `agent-platform/md-agent-server/.../chat/PendingConfirmationToolCodec.java` | 工具参数序列化 | 避免前端篡改待执行参数 |
| 6 | `agent-platform/md-agent-server/.../chat/ChatStreamService.java` | 暂停与恢复编排 | 定位 `TYPE_CONFIRM`、`confirm()`、`decideApproval()`、`resume()` |
| 7 | `.../src/test/.../chat/MyBatisPendingConfirmationStoreTest.java` | 持久化行为 | 一次性消费和归属 |
| 8 | `.../src/test/.../chat/PendingConfirmationToolCodecTest.java` | 参数编解码 | 安全边界 |

**阅读结论**

- 审批只提交 toolCallId 和 allow / deny，工具参数从服务端快照取。
- 待审批也占用会话执行权，避免同一会话同时跑两个决策链。
- 恢复时必须使用原始申请人的用户和会话，不能由审批请求覆盖。

## 9. Sandbox

**目标**：理解 Sandbox 不是项目自己启动 Pod，而是 Harness 通过 K8s 文件和 Agent Sandbox 控制器获得执行环境。

**预计时间**：25–35 分钟。

| 顺序 | 文件 | 作用 | 重点 |
| ---: | --- | --- | --- |
| 1 | `agent-platform/md-agent-server/.../config/SandboxProperties.java` | Sandbox 全局配置 | namespace、warm pool、router、隔离范围和快照 |
| 2 | `agent-platform/md-agent-server/.../config/SandboxInfrastructureConfig.java` | Sandbox 基础设施 Bean | KubernetesClient、TOS snapshot、MySQL lock |
| 3 | `agent-platform/md-agent-server/.../agent/ConfigurableAgentBuilder.java` | Harness Sandbox 装配 | `applyFilesystem()`、`applySandboxFilesystem()`、`buildHarness()` |
| 4 | `agent-platform/md-agent-server/.../sandbox/MysqlSandboxExecutionGuard.java` | 跨 Pod 沙箱执行锁 | key、owner token、租约续期和过期回收 |
| 5 | `agent-platform/sandbox-runtime/server.py` | Sandbox 内文件 API | 文件读写、路径限制和服务端口 |
| 6 | `agent-platform/sandbox-runtime/sandbox-template.yaml` | SandboxTemplate 示例 | runtime 镜像、Workspace、端口和资源 |
| 7 | `agent-platform/sandbox-runtime/sandbox-warmpool.yaml` | WarmPool 示例 | 预热实例池 |
| 8 | `agent-platform/sandbox-runtime/sandbox-smoke-claim.yaml` | SandboxClaim 示例 | 如何申请一个 Sandbox |
| 9 | `.../src/test/.../sandbox/MysqlSandboxExecutionGuardTest.java` | 锁行为测试 | 竞争、续租和释放 |

**阅读结论**

```text
ConfigurableAgentBuilder
  → KubernetesFilesystemSpec
  → agent-sandbox-controller / WarmPool / SandboxClaim
  → Sandbox Pod + workspace-runtime
  → 工具或文件操作
  → 会话结束时快照
```

- 当前平台负责“配置和调用”Sandbox，实际 Pod 生命周期由 Kubernetes 和 Agent Sandbox Controller 管理。
- Sandbox 主要用于 HARNESS 文件系统和工具执行环境。
- MySQL lock 解决跨 Pod 对同一隔离 key 的互斥。

## 10. Workspace、配置仓库和 TOS

**目标**：区分可维护配置、运行实例目录、会话状态和 TOS 快照。

**预计时间**：30–40 分钟。

| 顺序 | 文件 | 作用 | 重点 |
| ---: | --- | --- | --- |
| 1 | `agent-platform/md-agent-bootstrap/.../controller/workspace/WorkspaceConfigController.java` | 工作区配置 API | 目录、读写、删除、历史和回滚 |
| 2 | `agent-platform/md-agent-server/.../workspace/WorkspacePathGuard.java` | 路径安全边界 | 绝对路径、目录穿越、保留名和读写白名单 |
| 3 | `agent-platform/md-agent-server/.../workspace/WorkspaceConfigService.java` | TOS 配置仓库编排 | revision、版本校验、对象写入和 Sandbox 同步 |
| 4 | `agent-platform/md-agent-server/.../workspace/WorkspaceObjectStore.java` | 对象存储契约 | put / get / delete |
| 5 | `agent-platform/md-agent-server/.../workspace/TosWorkspaceObjectStore.java` | TOS 实现 | 对象 key 和错误映射 |
| 6 | `agent-platform/md-agent-server/.../workspace/WorkspaceConfigSyncMiddleware.java` | Agent 调用前配置投影 | revision 变化才同步到 Sandbox |
| 7 | `agent-platform/md-agent-server/.../agent/ConfigurableAgentBuilder.java` | 同步中间件接入点 | `applyTrace(HarnessAgent.Builder, ...)` |
| 8 | `agent-platform/md-agent-server/.../workspace/WorkspaceRuntimeService.java` | 运行态只读浏览 | state 中的 snapshot id → TOS tar → `MEMORY.md` |
| 9 | `agent-platform/md-agent-server/.../sandbox/TosRemoteSnapshotClient.java` | 会话快照上传下载 | tar、排除路径和对象 key |
| 10 | `.../src/test/.../workspace/WorkspacePathGuardTest.java` | 路径攻击测试 | 先读测试再看实现 |

**阅读结论**

- 可维护配置：TOS 正文 + MySQL revision / 指针 / 校验和 / 审计。
- 运行工作区：Sandbox `/workspace`。
- 会话状态：MySQL state，其中保存 snapshot 指针。
- 会话运行态文件：TOS tar 快照。
- 配置和会话快照必须分离，避免旧快照覆盖新配置。

## 11. RAG

**目标**：分别掌握“文档入库”和“检索问答”两条链路。

**预计时间**：35–45 分钟。

先读：

- `docs/agent/rag-module.md`
- `agent-platform/md-agent-bootstrap/src/main/resources/db/rag-schema.sql`
- `agent-platform/md-agent-server/src/main/resources/es/doc-vector-mapping.json`

### 11.1 文档入库

| 顺序 | 文件 | 作用 | 重点 |
| ---: | --- | --- | --- |
| 1 | `agent-platform/md-agent-bootstrap/.../controller/rag/RagController.java` | 上传、导入和 Wiki 同步入口 | 临时文件、JWT 用户和删除权限 |
| 2 | `agent-platform/md-agent-server/.../service/impl/RagIngestionServiceImpl.java` | 文档处理编排 | 文件识别、解析、清洗、切片、入库 |
| 3 | `agent-platform/md-agent-server/.../rag/RagTextUtils.java` | 文本清洗辅助 | 噪声、代码块保护和去重 |
| 4 | `agent-platform/md-agent-server/.../rag/RagIndexer.java` | ES / 向量写入 | embedding、bulk、syncRunId 和旧 chunk 清理 |
| 5 | `agent-platform/md-agent-server/.../service/impl/WikiSyncServiceImpl.java` | Wiki 同步链路 | 增量、全量、状态和失败恢复 |

### 11.2 检索问答

| 顺序 | 文件 | 作用 | 重点 |
| ---: | --- | --- | --- |
| 1 | `agent-platform/md-agent-server/.../service/impl/IntelligentRetrievalServiceImpl.java` | 检索核心 | 向量、关键词、RRF 和权限过滤 |
| 2 | `agent-platform/md-agent-server/.../rag/RagAccessControl.java` | 文档权限过滤 | private / public / user / group |
| 3 | `agent-platform/md-agent-server/.../service/impl/RagAnswerServiceImpl.java` | 统一问答链路 | 检索、Prompt、引用、MODEL / AGENT 两种生成 |
| 4 | `agent-platform/md-agent-server/.../service/RagAnswerService.java` | 页面和评测共用契约 | `answer()` 与 `answerForEvaluation()` |
| 5 | `agent-platform/md-agent-server/.../service/impl/RagAnswerRecordServiceImpl.java` | 问答样本归档 | 后续评测和问题定位 |
| 6 | `agent-platform/md-agent-server/.../tool/rag/RagIntelligentRetrievalTool.java` | Agent 工具入口 | 页面 RAG 与 Agent 工具共享检索 |
| 7 | `.../src/test/.../service/impl/RagAnswerServiceImplTest.java` | 问答链路测试 | 引用、模式、JWT 用户和评测入口 |
| 8 | `.../src/test/.../rag/RagTextUtilsTest.java` | 清洗与切片测试 | 边界文本 |

**阅读结论**

- 入库：解析 → 清洗 → 切分 → embedding → ES bulk write。
- 问答：检索 → 权限过滤 → 构造引用 Prompt → MODEL / AGENT 生成 → 记录。
- Agent 工具与页面接口共享同一检索和权限实现。
- 当前 RAG AGENT 是“平台检索一次 + Agent 生成”。

## 12. Trace 与运行观测

**目标**：理解一个 run 如何从事件变成调用树，并在断连后继续读取。

**预计时间**：25–35 分钟。

| 顺序 | 文件 | 作用 | 重点 |
| ---: | --- | --- | --- |
| 1 | `agent-platform/md-agent-server/.../chat/ChatStreamService.java` | runId 和 source 起点 | `RuntimeContext` 注入 Trace 属性 |
| 2 | `agent-platform/md-agent-server/.../agent/middleware/AgentRunTraceMiddleware.java` | 事件采集点 | Agent、模型、工具和子 Agent 阶段 |
| 3 | `agent-platform/md-agent-model/.../trace/model/AgentTraceRun.java` | Run 聚合模型 | 父子 run、来源和 Token |
| 4 | `agent-platform/md-agent-model/.../trace/model/AgentTraceEvent.java` | 事件模型 | `seq`、阶段、开始结束和 payload |
| 5 | `agent-platform/md-agent-server/.../trace/AgentTraceRegistry.java` | 热数据、读缓存和发布点 | 有界内存、seq 冻结、未命中回库 |
| 6 | `agent-platform/md-agent-server/.../trace/store/TraceStore.java` | 归档契约 | 写异步、读同步 |
| 7 | `agent-platform/md-agent-server/.../trace/store/AsyncTraceStore.java` | 异步批量归档 | 有界队列、单消费者、丢弃策略和指标 |
| 8 | `agent-platform/md-agent-server/.../trace/store/MyBatisTraceStore.java` | MySQL 读写实现 | run/event 查询与保留期删除 |
| 9 | `agent-platform/md-agent-server/.../trace/AgentRunEventTranslator.java` | 事件转前端调用树 | 阶段配对、父子关系、path 和 seq 透传 |
| 10 | `agent-platform/md-agent-server/.../trace/stream/TraceEventStream.java` | Trace SSE 数据面 | 游标、通知、兜底轮询和断点续传 |
| 11 | `agent-platform/md-agent-bootstrap/.../controller/trace/AgentTraceController.java` | 查询和订阅 API | 列表、详情、事件和 SSE |
| 12 | `agent-platform/md-agent-server/.../trace/store/TraceRetentionJob.java` | 历史清理 | 保留期 |

**阅读结论**

- `seq` 在写入时冻结，翻译时不能重排或重编号。
- 通知只负责唤醒，真实数据始终按客户端游标重读。
- 内存是有界热数据，MySQL 是归档权威。
- 归档异步，执行状态同步，两者可靠性要求不同。

## 13. 质量评测

**目标**：理解 Case、Run、Result，以及评测如何复用真实 Agent 链路并提取过程证据。

**预计时间**：35–45 分钟。

先读：

1. `docs/agent/evaluation-module.md`
2. `agent-platform/md-agent-bootstrap/src/main/resources/db/eval-schema.sql`

| 顺序 | 文件 | 作用 | 重点 |
| ---: | --- | --- | --- |
| 1 | `agent-platform/md-agent-bootstrap/.../controller/evaluation/EvaluationController.java` | Case / Run API | 权限、目标合并和运行创建 |
| 2 | `agent-platform/md-agent-server/.../evaluation/EvaluationCaseService.java` | Case CRUD 与校验 | 多维组合和允许目标 |
| 3 | `agent-platform/md-agent-server/.../evaluation/EvaluationRunService.java` | Run 创建、详情、取消和对比 | 目标快照、状态、P95 和维度聚合 |
| 4 | `agent-platform/md-agent-server/.../evaluation/EvaluationExecutor.java` | 评测执行器 | 串行 Case、执行分支、超时和证据 |
| 5 | `agent-platform/md-agent-server/.../evaluation/EvaluationTargetResolver.java` | 目标规范化 | 维度矩阵、REACT / HARNESS 校验 |
| 6 | `agent-platform/md-agent-server/.../evaluation/EvaluationExecutionEvidence.java` | 统一执行证据 | 答案、工具、Skill、子 Agent、来源和耗时 |
| 7 | `agent-platform/md-agent-server/.../evaluation/EvaluationCheckEvaluator.java` | 确定性检查器 | 每个检查类型和失败原因 |
| 8 | `agent-platform/md-agent-server/.../evaluation/EvaluationJudgeService.java` | LLM 影子判官 | 只在显式 Rubric 时执行，不参与通过率 |
| 9 | `agent-platform/md-agent-model/.../evaluation/EvaluationDimension.java` | 维度和目标矩阵 | 哪些维度允许哪些目标 |
| 10 | `agent-platform/md-agent-model/.../evaluation/EvaluationViews.java` | 前端聚合视图 | Run、Result、维度和对比 |
| 11 | `.../src/test/.../evaluation/EvaluationTargetResolverTest.java` | 目标矩阵测试 | 非法组合 |
| 12 | `.../src/test/.../evaluation/EvaluationCheckEvaluatorTest.java` | 检查语义测试 | 工具、子 Agent、RAG 和拒答 |

**阅读结论**

```text
Case：稳定输入与规则
Run：一次性批量执行和版本快照
Result：答案 + 执行证据 + 检查结果

执行：Agent / Workflow / RAG
判定：确定性检查
补充：LLM 影子判官
```

- 评测 Agent 复用真实 `ChatStreamService.evaluate()`。
- Harness 可以等待异步子 Agent 并合并父子 Trace。
- 取消是协作式，主要在 Case 之间检查。
- 当前 `MODEL` 独立执行器未开放。

## 14. 工作流与定时任务

**目标**：理解另一类 Agent 触发入口，以及它们如何复用 AgentManager。

**预计时间**：20–30 分钟。

### 14.1 工作流

| 顺序 | 文件 | 作用 | 重点 |
| ---: | --- | --- | --- |
| 1 | `agent-platform/md-agent-bootstrap/.../controller/workflow/WorkflowController.java` | 工作流定义 API | 保存、发布和校验 |
| 2 | `agent-platform/md-agent-bootstrap/.../controller/workflow/WorkflowRunController.java` | 工作流运行 API | 运行、记录和详情 |
| 3 | `agent-platform/md-agent-server/.../workflow/WorkflowValidator.java` | DAG 校验 | 无环、入口和可达性 |
| 4 | `agent-platform/md-agent-server/.../workflow/WorkflowEngine.java` | 执行引擎 | 拓扑顺序、边状态、节点执行和 fail-fast |
| 5 | `agent-platform/md-agent-server/.../workflow/store/WorkflowRunStore.java` | 运行读写契约 | run 与 node 生命周期 |
| 6 | `agent-platform/md-agent-server/.../workflow/store/MyBatisWorkflowRunStore.java` | 同步持久化 | 节点状态是执行真相 |

### 14.2 定时任务

| 顺序 | 文件 | 作用 | 重点 |
| ---: | --- | --- | --- |
| 1 | `agent-platform/md-agent-bootstrap/.../controller/schedule/ScheduleController.java` | 任务定义 API | 创建、启停和校验 |
| 2 | `agent-platform/md-agent-server/.../schedule/ScheduleAdminService.java` | 任务定义编排 | 校验、配额和 Quartz 同步 |
| 3 | `agent-platform/md-agent-server/.../schedule/QuartzScheduleBackend.java` | Quartz 适配 | cron / fixed rate / fixed delay |
| 4 | `agent-platform/md-agent-server/.../schedule/PlatformAgentQuartzJob.java` | Quartz 到平台桥接 | 只委托执行服务 |
| 5 | `agent-platform/md-agent-server/.../schedule/ScheduleExecutionService.java` | 定时执行 | 并发策略、AgentManager、超时和审批 |
| 6 | `.../src/test/.../schedule/ScheduleExecutionServiceTest.java` | 调度执行测试 | 并发和终态 |

**阅读结论**

- 工作流和工作流节点状态同步写库，因为它是执行真相。
- Quartz 只负责触发，实际执行必须走 AgentManager，才能保留权限、Sandbox、StateStore 和 Trace。

## 15. 认证、审计和平台观测

**目标**：理解请求身份如何进入 Agent，审计和运行指标如何产生。

**预计时间**：15–25 分钟。

| 顺序 | 文件 | 作用 | 重点 |
| ---: | --- | --- | --- |
| 1 | `md-security-webflux-spring-boot-starter/.../MdWebFluxSecurityAutoConfiguration.java` | WebFlux 安全配置 | JWT、公开路径和资源服务 |
| 2 | `md-security-webflux-spring-boot-starter/.../PlatformAuthorityConverter.java` | JWT → Spring Authority | 平台权限映射 |
| 3 | `md-security-webflux-spring-boot-starter/.../ReactiveCurrentUserArgumentResolver.java` | 当前用户注入 | Controller 用户来源 |
| 4 | `agent-platform/md-agent-bootstrap/.../config/ActorHeaderWebFilter.java` | 操作者身份覆盖 | 禁止客户端伪造 X-Operator |
| 5 | `agent-platform/md-agent-bootstrap/.../config/AuditWebFilter.java` | 审计入口 | 谁在何时调用什么接口 |
| 6 | `md-observability-webflux-spring-boot-starter/.../RequestContextWebFilter.java` | requestId / 上下文传播 | 跨服务日志串联 |
| 7 | `agent-platform/md-agent-server/.../analytics/AnalyticsTelemetryService.java` | 模型和工具事实数据 | 用量、延迟和成本 |
| 8 | `agent-platform/md-agent-server/.../analytics/AuditAdminService.java` | 审计查询 | 操作记录 |

## 16. 推荐 Review 节奏

### 2 小时核心路线

1. Agent 定义与装配：20 分钟。
2. Chat 与 SSE：20 分钟。
3. Run 状态与租约：25 分钟。
4. 上下文管理：25 分钟。
5. Trace：15 分钟。
6. 用剩余时间按兴趣选择 Sandbox / RAG / 评测之一。

### 4 小时完整路线

1. 先走 2 小时核心路线。
2. Sandbox + Workspace/TOS：30 分钟。
3. RAG：30 分钟。
4. 评测：30 分钟。
5. 工具权限 + HITL：20 分钟。
6. 工作流、调度、安全与观测：20 分钟。

## 17. 快速记忆图

```text
定义：
  DB Bundle
    → AgentDefinitionResolver
    → AgentDefinition
    → ConfigurableAgentBuilder

执行：
  Entry
    → ChatStreamService / ScheduleExecutionService / WorkflowEngine
    → AgentManager.stream
    → AgentRunCoordinator
    → Middleware
    → Model / Tool / Sandbox

文件与状态：
  State：MySQL
  Workspace 热数据：Sandbox
  工作区配置：TOS + MySQL revision
  会话快照：TOS

证据：
  Trace events
    → Registry
    → AsyncTraceStore
    → MySQL
    → EventTranslator
    → Trace UI

质量：
  Case → Run → TargetResolver → Executor
    → Evidence → CheckEvaluator
    → Result / Compare
```

## 18. 相关文档

- [面试学习规划](2026-12-11_agent-interview-learning-plan.md)
- [上下文管理](../architecture/context-management.md)
- [上下文、状态与 Workspace](../architecture/context-state-and-workspace.md)
- [RAG 模块](rag-module.md)
- [质量评测模块](evaluation-module.md)
- [Java 21 Sandbox SOP](../changelog/agent/2026-12-05_agent-sandbox-java21-sop.md)
- [Harness 默认沙箱持久化](../changelog/agent/2026-12-06_harness-default-sandbox-persistence.md)

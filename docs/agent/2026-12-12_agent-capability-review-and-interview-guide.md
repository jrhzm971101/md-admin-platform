# Agent Platform 12.3 后新增能力代码 Review、思维导图与面试手册

> 文档日期：2026-12-12  
> 后端基线：`md-admin-platform` 初始提交 `56b80fe chore: initialize md-admin-platform monorepo`  
> 前端基线：`md-platform-frontends` 初始提交 `e5ac45a feat(frontends): consolidate four SPA applications into one workspace`  
> 覆盖范围：基线之后到当前 `main` 的 Agent 平台能力演进，重点包括控制面、Chat/SSE、运行可靠性、上下文管理、Sandbox/Workspace、权限、可观测性、RAG、评测、定时任务和前端控制台。  
> 使用目标：既能按图索骥快速读代码，也能把这些实现组织成面试中的项目主线。  
> 路径缩写：`.../server/` = `md-admin-platform/agent-platform/md-agent-server/src/main/java/com/md/agentplatform/server/`；`.../bootstrap/` = `md-admin-platform/agent-platform/md-agent-bootstrap/src/main/java/com/md/agentplatform/`；`.../model/` = `md-admin-platform/agent-platform/md-agent-model/src/main/java/com/md/agentplatform/model/`；`md-platform-frontends/.../` = `md-platform-frontends/agent-contro-plane/src/`。

---

## 0. 先看结论：这个项目到底在解决什么问题

这不是一个“调用大模型完成一次问答”的 Demo，而是一个企业级 Agent 运行与治理平台。它要同时解决六类问题：

1. **定义可治理**：Agent、Prompt、模型、Skill、MCP、工具组和运行参数都存在控制面，发布后热装配，不靠改 YAML 重启。
2. **执行可控制**：同会话串行、租约、心跳、取消、审批暂停与恢复、失败终态和遗留任务回收。
3. **上下文可持续**：REACT 有硬上界，HARNESS 使用官方压缩/记忆/结果驱逐，配置统一解析并在 Trace 中留下事实。
4. **资源可隔离**：HARNESS 在 Kubernetes Sandbox 中执行，工作区配置走 TOS revision，会话状态和运行证据留在 MySQL。
5. **权限可分层**：平台准入、API 能力、具体资源使用/修改、Agent 工具执行规则、人工审批是不同层，不能混成一套。
6. **效果可度量**：RAG 可检索可引用，评测复用真实执行链路，以 Trace 证据做确定性检查，再用影子 LLM Judge 做辅助判断。

面试时的总叙事可以压缩成一句话：

> 我参与的是一个把 Agent 从“能运行”推进到“可发布、可隔离、可审计、可评测、可持续运营”的平台工程，核心难点不是接模型，而是运行时可靠性、上下文边界、权限分层和质量闭环。

---

## 1. 能力地图与优先级

| 优先级 | 能力 | 解决的问题 | 主要入口 | 核心代码 | 状态真相 |
| --- | --- | --- | --- | --- | --- |
| P0 | 控制面与 Agent 装配 | 数据库定义如何变成可执行 Agent | `AgentController` | `AgentDefinitionResolver`、`ConfigurableAgentBuilder`、`AgentManager`、`ControlPlanePublishService` | MySQL 控制面 |
| P0 | Chat/SSE 与运行可靠性 | 一次对话如何流式返回，如何防止重复执行、丢失取消和并发篡改 | `AgentChatController` | `ChatStreamService`、`AgentRunCoordinator`、`AgentRunExecutionStore`、`PendingConfirmationStore` | 执行表 + Trace + 确认工单 |
| P0 | 上下文管理 | 长会话如何不爆炸，HARNESS 如何收敛 | Agent 配置/对话 | `ContextPolicyResolver`、`ReactContextGuardMiddleware`、`ContextTelemetry` | MySQL State + Trace |
| P0 | Sandbox 与 Workspace | Agent 文件执行如何隔离、持久化和恢复 | HARNESS 执行 | `ConfigurableAgentBuilder`、`MysqlSandboxExecutionGuard`、`TosRemoteSnapshotClient`、`WorkspaceConfigService`、`sandbox-runtime/server.py` | Sandbox PVC + TOS + MySQL 指针 |
| P0 | 权限系统 | 谁能否进入平台、使用资源、执行工具、批准调用 | 网关/业务 API | `PlatformAuthorityConverter`、`DataRoleAccessService`、`ResourceAccessAuthorizer`、`RuleContextCompiler` | JWT + IAM RBAC + Agent 数据角色 + 工具规则 |
| P0 | 可观测与运营 | 一次 run 为什么慢、为什么错、影响多少 | Trace/概览/指标 | `AgentRunTraceMiddleware`、`AgentTraceRegistry`、`AsyncTraceStore`、`RequestContextWebFilter`、`OverviewService` | Trace 表 + Micrometer |
| P0 | RAG | 文档如何入库、检索、引用、问答和评测 | `/api/rag/**` | `RagIngestionServiceImpl`、`RagIndexer`、`IntelligentRetrievalServiceImpl`、`RagAnswerServiceImpl` | ES `doc_vector` + `md_rag_answer_record` |
| P0 | 评测 | 如何判断 Agent/RAG/工作流真的变好了 | `/api/evaluations/**` | `EvaluationRunService`、`EvaluationExecutor`、`EvaluationCheckEvaluator`、`EvaluationJudgeService` | 评测三表 + Trace 证据 |
| P1 | 定时任务 | Agent 如何按 Cron/固定频率运行 | `/api/schedules/**` | `ScheduleAdminService`、`QuartzScheduleBackend`、`ScheduleExecutionService` | `md_agent_schedule*` + Quartz |
| P1 | 前端控制台 | 如何把治理、观测、评测和知识库操作产品化 | Vue 路由 | `router.ts`、Chat/Trace/Knowledge/Evaluation/Workspace 页面 | 以后端 API 为准 |
| P1 | 工程化交付 | 镜像、部署、路由、迁移和发布 | `deploy/` | Dockerfile、portable-lite、部署脚本 | 发布镜像与部署配置 |

> 说明：工作流引擎、渠道、基础工具生态等在初始导入中已经存在，本文不把它们当作 12.3 后新能力的重点，但会在评测、定时任务和运行链路中说明它们如何被复用。

---

## 2. 全局主链路：先建立一张图

```mermaid
flowchart TD
    U[Browser / Channel / Schedule / Workflow] --> C[Controller]
    C --> S[ChatStreamService / ScheduleExecutionService / EvaluationExecutor]
    S --> AM[AgentManager.stream]
    AM --> RC[AgentRunCoordinator]
    RC --> A[ReActAgent / HarnessAgent]
    A --> M[Model]
    A --> T[Tools / MCP / Skill]
    A --> SB[Sandbox / Workspace]
    A --> ST[MySQL AgentState]
    A --> TR[AgentRunTraceMiddleware]
    TR --> REG[AgentTraceRegistry]
    REG --> Q[AsyncTraceStore]
    Q --> DB[(MySQL trace)]
    C --> P[PlatformPermissionWebFilter]
    P --> RA[ResourceAccessAuthorizer]
    RA --> DR[DataRoleAccessService]
    AM --> PC[RuleContextCompiler]
    PC --> TC[PermissionContextState]
```

### 2.1 必须记住的三条主线

**定义链：**

```text
MySQL Bundle
  -> AgentDefinitionResolver
  -> AgentDefinition
  -> ConfigurableAgentBuilder
  -> ReActAgent / HarnessAgent
  -> AgentManager 缓存
```

**执行链：**

```text
HTTP / SSE / Schedule / Workflow / Evaluation
  -> AgentManager.stream
  -> AgentRunCoordinator
  -> 中间件（权限、上下文、Trace、Workspace）
  -> 模型 / 工具 / Sandbox
  -> 运行终态 + Trace + 状态收口
```

**质量链：**

```text
RAG / Agent / Workflow
  -> Evaluation Case
  -> 独立会话执行
  -> Evidence (answer/tools/skills/sources/trace)
  -> 确定性 Check
  -> 影子 LLM Judge
  -> Result / Compare
```

### 2.2 三个“唯一入口”原则

1. **唯一装配入口**：`ConfigurableAgentBuilder.build()`。新增框架参数只加 typed 字段和 setter，不靠反射散落配置。
2. **唯一运行入口**：`AgentManager.stream()`。页面对话、渠道、定时任务、工作流和评测都必须经过它，才能共享租约、权限、Sandbox、StateStore 和 Trace。
3. **唯一资源事实**：定义在 MySQL 控制面，运行证据在 Trace/执行表，工作区正文在 TOS/Sandbox，不把不同真相混存。

---

## 3. 控制面与 Agent 装配

### 3.1 一句话定位

控制面负责把“用户配置的 Agent 定义”可靠地转换成“可执行 Agent 实例”，并在发布、回滚和资源变更后让运行实例与数据库定义保持一致。

### 3.2 最终目标

- Agent 定义可版本化、可发布、可回滚。
- 发布后只重建受影响 Agent，不重启整个服务。
- 装配失败不能覆盖仍在服役的旧实例。
- 运行时看到的每个资源都来自控制面，不存在本地 JSON/MD 兜底造成双源。

### 3.3 先看哪些类

| 顺序 | 类 | 作用 | 重点方法 |
| --- | --- | --- | --- |
| 1 | `agent-platform/md-agent-bootstrap/.../controller/agent/AgentController.java` | Agent 治理 HTTP 入口 | 创建、保存、发布、回滚、重载 |
| 2 | `.../server/agent/AgentAdminServiceImpl.java` | Agent 管理用例层 | 校验、授权、引用保护、发布编排 |
| 3 | `.../server/controlplane/ControlPlaneValidator.java` | 控制面字段组合校验 | 哪些配置必须同时存在、哪些组合非法 |
| 4 | `.../server/controlplane/ControlPlanePublishService.java` | 发布编排 | 先落库后热装配；MCP 先失效连接；回滚只置草稿 |
| 5 | `.../server/agent/AgentDefinitionResolver.java` | 行束转 typed 定义 | `resolveAll()`、`resolve()`、`resolve(bundle)` |
| 6 | `.../server/agent/ConfigurableAgentBuilder.java` | REACT/HARNESS 唯一装配入口 | `build()`、`buildReact()`、`buildHarness()` |
| 7 | `.../server/agent/AgentManager.java` | 运行时注册表和唯一执行入口 | `create()`、`reloadIfPresent()`、`stream()` |
| 8 | `.../model/agent/model/AgentDefinitionBundle.java` | 控制面完整定义束 | 主表 + 关联/绑定表 |
| 9 | `.../model/agent/model/AgentDefinition.java` | Builder 的 typed 输入 | 按功能回看字段，不需要一次背完 |

### 3.4 端到端链路

```text
AgentController
  -> AgentAdminServiceImpl
  -> ControlPlaneValidator
  -> ControlPlaneStore 落库
  -> ControlPlaneReadModel.invalidate()
  -> ControlPlanePublishService.hotReload()
  -> AgentDefinitionResolver.resolve()
  -> ConfigurableAgentBuilder.build()
  -> AgentManager 替换旧实例
```

### 3.5 关键设计取舍

- **为什么 Resolver 单独一层**：实体是数据库表的形状，`AgentDefinition` 是 Builder 的形状，二者演进节奏不同。把转换收在一处，新增字段只需要动 Resolver 和 Builder。
- **为什么发布后做定向重建**：改一个 Prompt 不应重建全部 Agent。`ControlPlanePublishService` 根据引用关系找到受影响对象；默认模型是特例，未声明 `model_ref` 的 Agent 也会被纳入。
- **为什么回滚不热装配**：回滚只是把旧版本快照写成新草稿，线上仍是当前已发布版本，必须再点一次发布才生效，避免误操作直接影响线上。
- **为什么单个 Agent 重建失败不回滚数据库**：数据库事务已经成功，失败的是运行实例替换。此时应记录失败并通过下一次重载修复，而不是制造“页面没发布、快照已存在”的不一致。

### 3.6 思维导图

```mermaid
mindmap
  root((控制面与装配))
    Definition
      AgentDefinitionBundle
      AgentDefinition
      MySQL 唯一真相
    Transform
      AgentDefinitionResolver
      停用不装配
      字段未接线显式告警
    Assembly
      ConfigurableAgentBuilder
      REACT
      HARNESS
      Tool / Model / Skill / MCP
      State / Trace / Sandbox
    Publish
      ControlPlanePublishService
      先落库
      后定向热装配
      MCP 先失效
      回滚不热装配
    Runtime
      AgentManager
      create / reload
      stream 唯一入口
```

### 3.7 面试怎么讲

**业务问题**：平台不能让每次改 Prompt、模型或工具都重启服务，也不能让数据库定义和运行实例长期不一致。

**方案**：控制面存定义，Resolver 做唯一转换，Builder 做唯一装配，PublishService 做发布编排，AgentManager 维护运行时缓存。

**亮点**：发布只重建引用方；MCP 先失效连接再重建；首次发布不依赖“实例已存在”；回滚不直接影响线上。

**追问准备**：

- 发布失败怎么办？数据库保留已发布事实，运行时记录失败，可再次重载；不能回滚数据库伪装成未发布。
- 如何保证旧实例不被半成品覆盖？`ConfigurableAgentBuilder` 先 build 成功，再替换缓存。
- 为什么不让实体直接转 Agent？数据库结构和 Builder API 的变化频率不同，统一转换点更可维护。

---

## 4. Chat/SSE 与运行可靠性

### 4.1 一句话定位

把一次用户对话变成可流式消费、可暂停审批、可取消、可恢复、跨副本不重复执行的事件流。

### 4.2 最终目标

- 首帧带 `runId/sessionId/userId`，后续 delta/tool/confirm/done 可被前端稳定消费。
- 同一 `(agent,user,session)` 同一时刻只有一个执行者。
- 服务重启或 Pod 失联后，过期租约可以回收，不会永久锁死会话。
- 取消是幂等命令，不把用户取消误报成系统失败。
- 工具审批参数不由前端回传，防止审批时篡改工具调用。

### 4.3 先看哪些类

| 顺序 | 类 | 作用 | 重点 |
| --- | --- | --- | --- |
| 1 | `.../controller/chat/AgentChatController.java` | Chat/Confirm SSE 入口 | 首帧、心跳、错误 body、JWT 身份 |
| 2 | `.../server/chat/ChatStreamService.java` | 对话业务编排 | `chat()`、`evaluate()`、`confirm()`、`decideApproval()` |
| 3 | `.../model/chat/response/ChatStreamEvent.java` | 流式事件契约 | run/delta/thinking/tool/confirm/error/done |
| 4 | `.../server/agent/AgentManager.java` | 统一执行入口 | `stream()` 外层协调器 |
| 5 | `.../server/runtime/AgentRunCoordinator.java` | 执行租约、心跳、收口、取消轮询 | `execute()`、`acquire()`、`cleanup*()` |
| 6 | `.../server/runtime/MyBatisAgentRunExecutionStore.java` | MySQL 执行状态机 | 唯一键抢会话、过期回收、owner 校验 |
| 7 | `.../server/runtime/AgentRunCancellationService.java` | 取消命令 | 幂等、只能操作自己的 run |
| 8 | `.../server/chat/MyBatisPendingConfirmationStore.java` | 待审批工具工单 | PENDING -> CONSUMED 条件更新 |
| 9 | `.../server/chat/ChatStreamService` + `ToolApprovalController` | 审批中心恢复 | 原申请人身份、原始参数快照 |
| 10 | `.../model/runtime/model/AgentRunExecutionStatus.java` | 执行状态机 | RUNNING/WAITING/CANCEL_REQUESTED/DONE/FAILED/CANCELLED/ORPHANED |
| 11 | `.../model/trace/response/AgentRunStatus.java` | Trace 状态词表 | 与执行状态刻意分离 |

### 4.4 端到端链路

```text
POST /api/agents/{agentId}/chat
  -> JWT + platform permission + resource use check
  -> ChatStreamService.chat()
  -> AgentManager.stream()
  -> AgentRunCoordinator.acquire(agent,user,session)
        -> insert md_agent_run_execution
        -> uk_active_session 抢占成功
  -> Agent 中间件 / 模型 / 工具
  -> 若 RequireUserConfirmEvent
        -> PendingConfirmationStore.create()
        -> SSE confirm 帧
        -> 状态 WAITING
  -> 用户/审批中心 confirm
        -> 从工单取原始 toolCalls
        -> 恢复原 session
  -> success/error/cancel
        -> run 状态收口
        -> 释放会话占用
```

### 4.5 关键不变量

1. **执行状态和 Trace 状态不是一套词表**。执行状态关心平台是否仍占用会话；Trace 状态面向页面展示和告警，允许异步归档和丢失。
2. **等待审批也占用会话**。否则旧工具调用未裁决时用户再发一轮，两个 run 会同时修改同一份状态。
3. **取消先进入 `CANCEL_REQUESTED`，再进入 `CANCELLED`**。这样“谁请求停止”和“执行是否真的停止”是两个可核查事实。
4. **审批使用服务端工具参数快照**。前端只能提交 allow/deny 和规则建议，不能改写待执行参数。
5. **工单一次性消费**。MySQL 条件更新 `PENDING -> CONSUMED` 保证多副本下只有一个请求能恢复。
6. **执行身份仍是原申请人**。审批人只做决策，不把工具执行归到审批人名下。

### 4.6 思维导图

```mermaid
mindmap
  root((Chat 与运行可靠性))
    Entry
      AgentChatController
      SSE 心跳
      JWT 身份
    Orchestration
      ChatStreamService
      run / delta / tool / confirm / done
      evaluate 复用同一链路
    Lease
      AgentRunCoordinator
      (agent,user,session)
      acquire
      heartbeat
      cleanup
      lease lost -> interrupt
    State
      AgentRunExecutionStatus
      CANCEL_REQUESTED
      ORPHANED
    Approval
      PendingConfirmationStore
      原始参数快照
      一次性消费
      原申请人恢复
    Cancel
      AgentRunCancellationService
      幂等
      只能取消自己的 run
```

### 4.7 面试怎么讲

**问题**：Agent 执行是长任务，用户可能重复提交、断网、取消、服务重启或工具需要人工审批；如果没有平台级状态机，会话会重复执行、永久锁死或把取消误报成故障。

**方案**：Chat 层只负责帧组装；AgentManager 作为唯一执行入口；Coordinator 用 MySQL 唯一键和租约保证同会话串行，用心跳和过期回收处理崩溃；审批工单持久化原始参数并条件消费。

**关键取舍**：不靠 JVM 锁，因为要跨 Pod；观测 Trace 可以异步丢弃，但执行状态必须同步、可抢占、可审计，所以两套状态词表刻意分开。

**追问准备**：

- 两个副本同时启动怎么办？`uk_active_session` 只有一个 insert 成功，另一个收到 `RunAlreadyActiveException`。
- Pod 被 kill 后会话会永久锁住吗？租约过期后新 run 通过条件更新把旧记录置为 `ORPHANED` 或 `CANCELLED`，再抢占。
- 用户点两次取消会怎样？终态或 `CANCEL_REQUESTED` 直接返回当前状态。
- 审批人能不能改工具参数？不能，参数从 pending 工单快照读取。

---

## 5. 上下文管理

### 5.1 一句话定位

上下文管理解决“模型这一轮记得多少、什么时候裁剪、裁剪后如何不反弹”的问题。REACT 采用平台轻量守卫保证有界，HARNESS 使用官方压缩、记忆和工具结果驱逐体系。

### 5.2 最终目标

- 长会话不能无限增长，必须有硬上界。
- 工具结果和旧轮次被裁剪后，本次输入和持久化 State 同步更新，下一轮不反弹。
- REACT 不生成长期记忆，不假装自己具备 HARNESS 的压缩/记忆能力。
- HARNESS 不允许把上下文保护完全关闭。
- 每次推理都能在 Trace 中解释：用了什么策略、预算多少、裁剪前后 Token、是否溢出重试。

### 5.3 先看哪些类

| 顺序 | 类 | 作用 | 重点 |
| --- | --- | --- | --- |
| 1 | `.../server/agent/AgentDefinitionResolver.java` | 行束字段转定义 | 上下文/记忆/压缩字段如何映射 |
| 2 | `.../server/agent/ContextPolicyResolver.java` | 分散字段转最终策略 | `resolve()`、`effectiveMode()`、`resolveMemoryFlush()` |
| 3 | `.../server/agent/ConfigurableAgentBuilder.java` | 策略装配 | `buildReact()` 挂守卫；`buildHarness()` 接 Memory/Compaction/Eviction |
| 4 | `.../server/agent/middleware/ReactContextGuardMiddleware.java` | REACT 硬上界 | `onReasoning()`、`guardMessages()`、`emergencyTrim()` |
| 5 | `.../server/agent/middleware/ContextTelemetry.java` | 单次推理指标交接 | `publish()`、`read()`、`clear()` |
| 6 | `.../server/agent/middleware/AgentRunTraceMiddleware.java` | 把上下文指标写进 Trace | `onReasoning()` 中合并 policy/telemetry |
| 7 | `.../config/ContextProperties.java` | 全局默认预算与裁剪参数 | 窗口比例、fallback、工具结果预览 |
| 8 | `md-platform-frontends/agent-contro-plane/src/components/controlplane/HarnessContextAdvancedDialog.vue` | HARNESS 高级配置 UI | 参数裁剪、结果筛选、JSON 组装修正 |

### 5.4 端到端链路

```text
md_agent_runtime / md_agent_memory
  -> AgentDefinitionResolver
  -> AgentDefinition
  -> ContextPolicyResolver.resolve()
  -> EffectiveContextPolicy
  -> ConfigurableAgentBuilder
       ├─ REACT   -> ReactContextGuardMiddleware
       └─ HARNESS -> CompactionConfig
                   -> MemoryConfig / FlushTrigger
                   -> ToolResultEvictionConfig
  -> 一次推理
  -> ContextTelemetry
  -> AgentRunTraceMiddleware.payload.metrics
```

### 5.5 REACT 与 HARNESS 的核心区别

| 维度 | REACT | HARNESS |
| --- | --- | --- |
| 目标 | 有界，不无限增长 | 官方收敛，可压缩和沉淀记忆 |
| 是否摘要 | 否 | 是 |
| 是否长期记忆 | 否 | 是，Flush/Consolidation |
| 工具结果处理 | 平台裁首尾预览 | 官方驱逐 + 平台配置 |
| 超限处理 | 先裁、删旧轮、截断，仍超限则紧急裁剪并重试一次 | 官方压缩/驱逐/记忆体系 |
| 配置原则 | `OFF/DEFAULT/CUSTOM`，REACT 可关守卫 | HARNESS `OFF` 不安全，回落 `DEFAULT` |
| 面试关键词 | 只守不记 | 官方收敛 |

### 5.6 预算与 Flush 的优先级

```text
上下文预算：
  显式 maxContextTokens
  > 模型上下文窗口 × windowRatioPercent
  > fallbackBudgetTokens

压缩/记忆模型：
  专属 compactionModelRef / memoryModelRef
  > auxiliaryModelRef
  > 主模型

HARNESS DEFAULT Flush：
  没有任何显式配置时注入 THROTTLED + 默认 10 分钟

HARNESS CUSTOM Flush：
  旧版 flushTrigger 优先
  > memoryFlushMode / memoryFlushIntervalMs
```

### 5.7 关键不变量

1. `ContextPolicyResolver` 只决定“最终是什么”，Builder 只负责“怎么装配”。
2. 裁剪后必须同时更新 `ReasoningInput.messages()` 和持久化 `AgentState.contextMutable()`。
3. 旧完整轮次按 USER 边界删除，不能留下半个工具调用/结果。
4. 最新 USER 消息必须保留。
5. 历史 run 的上下文策略不能被当前配置重写；Trace 记录的是当时事实。
6. HARNESS 的 `OFF` 只能在读取旧数据时安全回落，保存入口应拒绝。

### 5.8 思维导图

```mermaid
mindmap
  root((上下文管理))
    Config
      AgentDefinition
      ContextPolicyResolver
      EffectiveContextPolicy
      OFF / DEFAULT / CUSTOM
    REACT
      ReactContextGuardMiddleware
      工具结果裁剪
      删除旧轮次
      截断长文本
      overflow 重试一次
      State 同步
    HARNESS
      官方 Compaction
      Memory Flush
      Consolidation
      ToolResultEviction
      不可 OFF
    Telemetry
      ContextTelemetry
      budget
      before / after tokens
      pruned / dropped / truncated
      overflowRetried
    Trace
      AgentRunTraceMiddleware
      历史事实不重写
```

### 5.9 面试怎么讲

**业务问题**：长对话和工具结果会让上下文持续膨胀，超过模型窗口后要么报错，要么成本失控。

**方案**：REACT 用平台轻量守卫保证硬上界，HARNESS 复用官方压缩、记忆和驱逐；数据库配置先经过 Resolver 形成唯一 `EffectiveContextPolicy`，再由 Builder 装配；每次推理把策略和裁剪指标写入 Trace。

**亮点**：不是简单“超过就截断”，而是按工具结果、完整轮次、长文本、模型 overflow 重试分层处理；同时保证裁剪后的持久化状态也更新，避免下一轮反弹。

**边界**：TokenCounter 是估算；HARNESS 内部实际压缩次数当前不可得；REACT 被删除的旧上下文不会自动恢复。

**追问准备**：

- 为什么 REACT 不做摘要？平台目标是“有界”，不是“完整记忆”；摘要和 Consolidation 交给 HARNESS，避免两套记忆系统互相覆盖。
- 为什么 HARNESS 不能 OFF？HARNESS 的工作区和会话更容易长跑，没有压缩/驱逐会导致不可控增长。
- 如何证明裁剪有效？Trace 记录 `contextBudgetTokens`、`contextTokensBefore/After`、`contextToolResultsPruned`、`contextMessagesDropped`、`contextTruncated`、`contextOverflowRetried`。

---

## 6. Sandbox 与 Workspace

### 6.1 一句话定位

Sandbox 解决“Agent 在哪里安全执行命令和读写文件”；Workspace 解决“文件如何持久化、版本化、恢复和展示”。两者共同把 HARNESS 的文件能力从宿主机文件系统提升为可隔离、可恢复的运行环境。

### 6.2 最终目标

- 命令在 Kubernetes Sandbox 中执行，工作目录受限于 `/workspace`。
- 不同 Agent/用户/会话按隔离键获得独立执行环境和跨 Pod 锁。
- 会话结束时工作区快照进 TOS，状态指针留在 MySQL StateStore。
- 可维护配置与运行态文件分离：配置走 TOS revision，记忆走运行时快照。
- 本地模式可直接使用宿主机 workspace，不要求 TOS 凭证。
- 路径逃逸、符号链接写入、超时、超大输出和超大上传都应被拒绝。

### 6.3 先看哪些类

| 顺序 | 类/文件 | 作用 | 重点 |
| --- | --- | --- | --- |
| 1 | `.../server/agent/ConfigurableAgentBuilder.java` | Sandbox 装配入口 | `applyFilesystem()`、`applySandboxFilesystem()`、`resolveStateStore()` |
| 2 | `.../server/config/SandboxProperties.java` | Sandbox 配置 | namespace、warm pool、workspace root、router、snapshot、isolation |
| 3 | `.../server/config/SandboxInfrastructureConfig.java` | K8s client、snapshot client、lock guard 装配 | TOS/K8s 基础设施 |
| 4 | `.../server/sandbox/MysqlSandboxExecutionGuard.java` | 跨 Pod 沙箱执行锁 | 租约、续期、过期清理、agent scope |
| 5 | `.../server/sandbox/TosRemoteSnapshotClient.java` | TOS 快照读写 | 上传/下载/存在性、排除受管配置 |
| 6 | `agent-platform/sandbox-runtime/server.py` | Sandbox Runtime HTTP 服务 | `/execute`、`/upload`、`/download`、路径安全、超时和输出限制 |
| 7 | `.../server/workspace/WorkspaceConfigService.java` | TOS 配置仓库 | revision、版本、diff、回滚、同步到 Sandbox |
| 8 | `.../server/workspace/WorkspaceConfigSyncMiddleware.java` | 每次调用前同步配置 | revision marker、只同步一次、失败中止 |
| 9 | `.../server/workspace/WorkspaceRuntimeService.java` | 运行态文件只读浏览 | MySQL State -> snapshot -> TOS -> `MEMORY.md/memory/**` |
| 10 | `.../server/workspace/WorkspacePathGuard.java` | 逻辑路径安全 | 禁止逃逸、受管目录和非法路径 |
| 11 | `.../server/workspace/WorkspaceAdminService.java` | 本地模式文件 CRUD | 直接读写宿主机 workspace |

### 6.4 端到端链路

```text
HARNESS Agent 调用
  -> KubernetesFilesystemSpec
  -> 按 SandboxIsolationKey 获取 Sandbox
  -> MysqlSandboxExecutionGuard.tryEnter()
        -> lock_key + owner_token + lease
  -> WorkspaceConfigSyncMiddleware
        -> 读 /workspace/.workspace-config-revision
        -> 不一致则从 TOS 拉配置并上传
  -> Agent 在 /workspace 执行命令
  -> 会话释放
  -> 工作区 tar 上传 TOS
  -> snapshot.id 写回 MySQL SandboxState
  -> 释放执行锁和 Sandbox
```

### 6.5 为什么需要跨 Pod 锁

Kubernetes Sandbox 可能在不同副本、不同 Pod 上运行；仅靠 JVM `synchronized` 不能保证同一逻辑工作区串行。`MysqlSandboxExecutionGuard` 用 `lock_key` 主键、`owner_token` 和过期时间实现租约：

```text
UPDATE 过期锁 -> 抢到
否则 INSERT IGNORE
最后 SELECT 校验 owner + lease 未过期
```

锁续期线程定期执行，释放时按 `owner_token` 条件删除，避免误删其他执行者的新锁。

### 6.6 配置与快照为什么要分离

TOS 会话快照会主动排除：

```text
AGENTS.md
tools.json
.workspace-config-revision
subagents/
knowledge/
```

原因：这些是可维护配置，由 `WorkspaceConfigService` 独立管理。如果它们进入会话快照，Sandbox 停止时会把旧配置写回快照，下一次恢复时再被配置 revision 覆盖，形成双写和短暂旧配置窗口。

### 6.7 关键不变量

1. Sandbox 命令只允许在 workspace 内执行，路径不能逃逸。
2. 写入路径不允许经过符号链接。
3. 命令有最大超时，输出和上传有大小上限；超时进程组要杀掉。
4. 可维护配置正文在 TOS，MySQL 只存指针、版本、checksum 和审计。
5. 每次配置写入分配新 revision；更新必须带 `expectedVersion`，冲突返回 409。
6. 同步配置失败应中止本次 Agent 调用，不能继续使用旧配置。
7. `MEMORY.md` 和 `memory/**` 只读展示，不进入配置 CRUD。
8. 本地模式直接落盘，不存在 MySQL 工作区副本。

### 6.8 思维导图

```mermaid
mindmap
  root((Sandbox 与 Workspace))
    Sandbox
      KubernetesFilesystemSpec
      warm pool
      isolation scope
      workspace /workspace
    Safety
      Path confinement
      symlink reject
      timeout
      output limit
      upload limit
      clean env
    Coordination
      MysqlSandboxExecutionGuard
      lock_key
      owner_token
      lease renew
    Snapshot
      TOS tar
      snapshot.id in MySQL State
      exclude managed config
    Config
      TOS immutable revision
      MySQL pointer/version/audit
      WorkspaceConfigSyncMiddleware
      revision marker
    Runtime View
      WorkspaceRuntimeService
      MEMORY.md / memory only
      read only
```

### 6.9 面试怎么讲

**业务问题**：Agent 需要执行 shell、读写文件，不能让它在宿主机上裸跑；工作区还要在会话结束后保留，下一次恢复时能看到上次文件。

**方案**：HARNESS 通过 `KubernetesFilesystemSpec` 接入 Sandbox；TOS 存会话快照和配置 revision；MySQL StateStore 存快照指针；跨 Pod 执行锁保证同一逻辑工作区串行；配置和快照分离，避免旧配置回写。

**亮点**：把“运行热文件、可维护配置、会话状态、运行证据”分成四层存储；路径、符号链接、超时、输出和上传都有边界。

**追问准备**：

- Sandbox 创建失败怎么办？装配时要求 bean 存在；执行前失败会进入 Trace 引导链路，不能让 Agent 在没有文件后端的情况下静默运行。
- Pod 中途退出怎么办？执行锁有租约和过期清理；快照丢失需要从 StateStore 和 TOS 恢复策略处理。
- 为什么不用 MySQL 存工作区正文？大文件、版本和二进制不适合 MySQL；TOS 更适合不可变对象，MySQL 只保存指针和审计。
- 本地模式与 Sandbox 模式如何切换？配置开关决定 Builder 是否接 Sandbox；本地模式直接使用宿主机 workspace。

---

## 7. 权限系统

### 7.1 一句话定位

权限系统不是一张 RBAC 表，而是五层协作：

1. **身份认证**：JWT 证明你是谁。
2. **平台准入**：你能进入哪个平台。
3. **平台能力**：你能执行哪类 API 操作。
4. **资源使用/修改**：你能使用或修改哪个 Agent/Prompt/Tool/Workflow。
5. **运行期工具权限**：Agent 执行工具时是 `ALLOW/ASK/DENY`，以及是否需要人工审批。

### 7.2 最终目标

- 不把“能看到资源”和“能使用资源”混为一谈。
- 不把 Agent 工具权限和平台 RBAC 混成一套规则。
- 权限变更后旧 JWT、旧会话、旧运行实例都不能长期绕过新策略。
- 前端隐藏按钮只改善体验，真正的授权必须在后端。
- 审批必须可追溯、不可篡改、不可重复消费。

### 7.3 先看哪些类

| 顺序 | 类 | 作用 | 重点 |
| --- | --- | --- | --- |
| 1 | `md-iam/.../security/JwtService.java` | 签发 RS256 JWT | `platforms`、`platform_roles`、`platform_permissions`、`pv`、`jti` |
| 2 | `md-security-.../authority/PlatformAuthorityConverter.java` | JWT claim 转 Spring Authority | 只认当前平台的角色/权限 |
| 3 | `md-iam/.../service/RbacService.java` | IAM 角色/权限/成员分配 | 角色 CRUD、权限组合、版本递增 |
| 4 | `md-iam/.../service/RbacAccessGuard.java` | IAM 管理接口保护 | 防止越权维护角色和权限 |
| 5 | `.../security/PlatformPermissionWebFilter.java` | Agent API 粗粒度闸门 | 按路径和方法映射 `agent:use/agent:manage` 等 |
| 6 | `.../security/ResourceAccessAuthorizer.java` | `@PreAuthorize` 统一入口 | `hasPlatformPermission()`、`requireAgentInvocation()` |
| 7 | `.../server/dataaccess/DataRoleAccessService.java` | 数据角色资源授权 | `snapshot()`、`canAccess()`、`requireDefinitionResources()` |
| 8 | `.../server/permission/RuleContextCompiler.java` | 工具规则编译 | DB 规则 -> `PermissionContextState` |
| 9 | `.../server/agent/PermissionAwareTool.java` | 参数级规则匹配 | 包装原工具，补 `ruleContent` 匹配 |
| 10 | `.../server/permission/RuleContentMatcher.java` | 确定性条件语法 | `key=value`、`&&`、点号嵌套，不执行脚本 |
| 11 | `.../server/agent/AgentManager.java` | 旧会话权限同步 | `syncPermissionContext()` |
| 12 | `.../server/chat/ChatStreamService.java` + `MyBatisPendingConfirmationStore.java` | ASK/审批 | 原始参数快照、一次性消费、原申请人恢复 |

### 7.4 五层权限模型

```text
L1 JWT 认证
  -> L2 网关平台准入 (platforms)
  -> L3 平台 API 能力 (platform_permissions.agent)
  -> L4 具体资源使用/修改
       -> 创建人
       -> 数据角色显式授权
       -> ADMIN / SUPER_ADMIN / agent:manage
  -> L5 Agent 工具规则
       -> ALLOW / ASK / DENY
       -> ASK 进入人工确认工单
```

### 7.5 资源共享读取与数据使用

当前实现遵循“共享可见、授权使用、受限修改”：

- Agent、Prompt、Skill、MCP、Model、Tool、Middleware、ToolGroup、Workflow、Channel、Environment、Schedule、Workspace 可选资源、RAG 文档列表/详情/检索：平台用户可读。
- Agent 对话、确认、运行状态、取消：必须通过 `agent:use` 且数据角色覆盖 Agent 调用链。
- Agent 调用链递归校验：Agent、Prompt、主/备模型、Skill、MCP、Tool、ToolGroup 成员、Middleware、Environment、SubAgent 及其依赖。
- 写操作：创建人、显式数据角色授权或管理员。
- 管理员：全局 `ADMIN`、`SUPER_ADMIN` 或 Agent 平台 `agent:manage`。

### 7.6 工具规则与人工审批

`RuleContextCompiler` 将数据库中的工具规则编译为 AgentScope 的 `PermissionContextState`：

```text
PermissionRule
  -> 目标 TOOL / TOOL_GROUP
  -> 展开到实际工具
  -> ALLOW / ASK / DENY
  -> PermissionAwareTool.matchRule()
  -> RuleContentMatcher
```

工具规则变更后：

```text
规则落库
  -> PermissionRuleReloadService 找到受影响 Agent
  -> 只重载已装配且确实受影响的 Agent
  -> AgentManager 在每次 stream 前同步旧会话的 PermissionContext
```

当工具命中 `ASK`：

```text
RequireUserConfirmEvent
  -> ChatStreamService 创建 md_agent_confirmation
  -> SSE 返回 confirm
  -> 用户或审批中心决定 allow/deny
  -> 从工单读取原始 ToolUseBlock
  -> 恢复原 session
```

### 7.7 关键不变量

1. JWT 中只认当前平台的权限，防止 data 的 ADMIN 满足 agent 的 `hasRole('ADMIN')`。
2. 能看到资源不等于能使用；运行入口必须递归校验调用链。
3. `ruleContent` 只支持确定性表达式，不执行脚本，不把自然语言当规则。
4. 规则变更后旧会话也要同步最新 `PermissionContext`。
5. 审批参数不能由前端回传；工单必须保存原始参数快照。
6. 工单消费必须条件更新，防止多副本重复审批。
7. 审批决定不改变工具执行身份，仍是原申请人。

### 7.8 思维导图

```mermaid
mindmap
  root((权限系统))
    Identity
      JWT RS256
      jti
      pv
      platforms
    Platform
      Gateway coarse access
      platform_roles
      platform_permissions
      PlatformAuthorityConverter
    API
      PlatformPermissionWebFilter
      agent:use
      agent:manage
      approval:review
    Resource
      DataRoleAccessService
      owner
      md_role_user + md_role_permission
      recursive dependency check
    Tool
      PermissionRule
      RuleContextCompiler
      ALLOW / ASK / DENY
      RuleContentMatcher
      PermissionAwareTool
    HITL
      md_agent_confirmation
      parameter snapshot
      conditional consume
      original applicant
```

### 7.9 面试怎么讲

**业务问题**：企业 Agent 平台不能只做登录，还要回答“谁能进入平台、谁能用哪个 Agent、Agent 能不能调用某个工具、危险工具是否需要人批准”。

**方案**：JWT + 网关做平台准入，业务服务做 API 能力校验，数据角色做具体资源授权，工具规则做运行期 ALLOW/ASK/DENY，审批工单负责暂停和恢复。

**亮点**：明确区分“读资源”和“用资源”；Agent 调用链递归校验依赖；规则变更会同步旧会话；审批参数服务端快照、一次性消费。

**边界与注意**：

- 文档中曾设计过 `md_approval_ticket/md_approval_decision`，当前实际代码的待确认工单是 `md_agent_confirmation`；面试时以实际实现为准。
- 当前 `ruleContent` 只支持受限的 key=value 条件，不应说成“支持任意策略表达式”。
- RAG 当前读取是平台内共享，删除才按 owner/管理员；不要把它讲成完整文档级 ACL。

**追问准备**：

- 为什么平台权限和数据角色要分开？平台权限回答“能不能做这类操作”，数据角色回答“能不能操作这个具体资源”。
- 为什么 Agent 调用要校验依赖资源？只校验 Agent 本身会让用户绕过 Prompt/Model/Tool 的授权。
- 规则改了旧会话怎么办？`AgentManager.syncPermissionContext()` 在每次 stream 前比较并替换。
- 审批为什么不能复用普通确认？普通确认只解决当前用户交互；审批还需要审批人权限、原申请人身份、工单审计和跨副本一次性消费。

---

## 8. 可观测与运营优化

### 8.1 一句话定位

可观测不是“多打几行日志”，而是把一次 Agent 执行变成可解释、可定位、可复盘的事实链：请求从哪来、用了什么上下文策略、调用了哪些模型和工具、为什么失败、影响多少。

### 8.2 最终目标

- 一个 requestId 串起 Nginx、Gateway、Agent 和异步线程。
- 一次 run 有明确终态和稳定 errorCode，不永久停留在 RUNNING。
- Trace 能看到 Agent、推理、模型、工具、子 Agent 的层级和耗时。
- 观测系统不能反过来阻塞或拖垮业务主流程。
- 概览页能回答“今天平台是否健康”，并给出可行动的关注项。

### 8.3 先看哪些类

| 顺序 | 类 | 作用 | 重点 |
| --- | --- | --- | --- |
| 1 | `.../agent/middleware/AgentRunTraceMiddleware.java` | 运行过程记录 | 五个 stage、run 树、token、错误分类、父/子 run |
| 2 | `.../trace/AgentTraceRegistry.java` | 热数据与归档入口 | `start/beginStage/endStage/finish`、内存淘汰、SSE 唤醒 |
| 3 | `.../trace/store/AsyncTraceStore.java` | 异步落库 | 有界队列、单消费者、批量、丢弃指标、保序 |
| 4 | `.../trace/AgentRunEventTranslator.java` | 领域事件转页面节点 | Trace 树、阶段状态、子 Agent |
| 5 | `md-observability-.../RequestContextWebFilter.java` | requestId/traceId 入口 | 生成或复用、MDC、响应头 |
| 6 | `md-observability-.../MdcTaskDecorator.java` | 异步线程 MDC 传播 | 提交时复制、执行后恢复 |
| 7 | `.../config/AsyncConfig.java` | agentExecutor 指标 | active、queue.depth、rejected、pool.size |
| 8 | `.../analytics/AnalyticsTelemetryService.java` | 模型/工具/审计事实 | 异步写入、去重、成本与用量 |
| 9 | `.../overview/OverviewService.java` | 运营概览聚合 | 一次快照、统一口径、关注项 |
| 10 | `.../trace/stream/TraceEventStream.java` | Trace SSE | 游标、断点重读、兜底轮询 |
| 11 | `md-platform-frontends/.../components/TraceTree.vue` | 调用树展示 | 层级、耗时、Token、选中节点 |

### 8.4 两条观测主线

| 主线 | 回答的问题 | 数据形态 | 页面 |
| --- | --- | --- | --- |
| 业务 Trace | 这次 run 具体发生了什么 | run + 层级 event + payload.metrics | 执行链路详情 |
| 运行 Metrics | 系统容量是否健康 | Micrometer counter/gauge/timer | Prometheus/运维 |

不要把两者混在一起：

- Trace 可以异步归档，队列满时允许丢弃并计数。
- 执行状态必须同步、可抢占、可审计，不能丢。
- Prometheus 适合看队列深度、线程池和拒绝数；Trace 适合看单次请求的因果链。

### 8.5 端到端链路

```text
Nginx / Browser
  -> Gateway / RequestContextWebFilter
  -> MDC: requestId + traceId
  -> AgentRunTraceMiddleware
       onAgent
       onReasoning
       onModelCall
       onActing
       onSystemPrompt
  -> AgentTraceRegistry
       -> 内存热数据
       -> AsyncTraceStore 有界队列
       -> 单消费者批量写 MySQL
       -> TraceEventStream 唤醒页面
  -> AgentRunEventTranslator
  -> Trace UI
```

### 8.6 终态与错误码

Trace 终态：

```text
RUNNING / SUCCESS / FAILED / CANCELLED / TIMEOUT / REJECTED
```

稳定错误码：

```text
USER_CANCELLED
RUN_TIMEOUT
RATE_LIMITED
QUOTA_EXCEEDED
CONTEXT_OVERFLOW
MODEL_TIMEOUT
TOOL_TIMEOUT
SANDBOX_TIMEOUT
MCP_ERROR
CHANNEL_ERROR
INTERNAL_ERROR
```

分类优先级：取消 > 上下文溢出 > 超时 > 限流/配额 > 普通异常。历史 `DONE/ERROR` 在读取时兼容，未知脏状态按失败处理，不能伪装成运行中。

### 8.7 为什么 Trace 写库要异步且有界

- 一次 Agent 问答可能产生几十条事件，同步写就是几十次数据库往返，直接打在用户延迟上。
- 无界队列在数据库变慢时会吃光堆内存。
- 多消费者会打乱同一 run 的事件顺序。
- 队列满时正确取舍是“丢观测数据并计数告警”，而不是阻塞业务线程。
- 关停时要尽量刷队列，避免最后一次调用的事件刚好丢失。

### 8.8 思维导图

```mermaid
mindmap
  root((可观测与运营))
    Context
      requestId
      traceId
      MDC
      async propagation
    Trace
      AgentRunTraceMiddleware
      AgentTraceRegistry
      stage tree
      child runs
      token
      errorCode
    Storage
      memory hot data
      AsyncTraceStore
      bounded queue
      batch write
      drop counter
      MySQL archive
    Metrics
      agentExecutor
      queue depth
      rejected tasks
      trace archive
      model calls
      tool calls
    Operations
      OverviewService
      attention items
      audit
      quotas
    UI
      TraceTree
      TraceDetailPage
      OverviewPage
      AnalyticsPage
```

### 8.9 面试怎么讲

**业务问题**：Agent 一次请求跨模型、工具、Sandbox、子 Agent 和异步线程，出错时只看一条错误日志无法定位。

**方案**：入口生成一次 requestId/traceId，并贯穿 Reactor 和异步线程；中间件按 stage 记录 Trace；内存提供实时数据，异步有界队列批量落库；Prometheus 记录队列和线程池容量；概览页做统一口径聚合。

**亮点**：观测是旁路，不阻塞主流程；队列满会丢数据但有指标；执行状态与 Trace 状态分离；历史 run 的策略不被当前配置重写。

**追问准备**：

- 页面一直转圈怎么查？先看 run 终态/errorCode，再看 Agent 异常日志和租约状态。
- Trace 缺节点怎么办？看 archive queue depth、dropped tasks、write duration，再查数据库写入。
- 为什么队列满不阻塞？观测数据丢一条只是少一个节点，阻塞会拖垮真实业务。
- 为什么 requestId 只生成一次？否则 Nginx、Gateway、Agent 日志无法串成同一次请求。

---

## 9. RAG 知识库

### 9.1 一句话定位

RAG 不是一个单独的检索工具，而是一条由页面 API 和 Agent 工具共享的知识链路：文档入库、清洗切片、向量/索引写入、三路召回、RRF 融合、引用约束、答案记录和评测复用。

### 9.2 最终目标

- 支持 PDF/Word/文本等文档入库和 URL/本地路径导入。
- 文档按父文档聚合，chunk 不冒充文档。
- 检索同时利用 BM25、稀疏向量和稠密 kNN，提升召回稳定性。
- 问答返回可追溯引用；知识不足时明确拒答。
- 页面问答与 Agent 工具复用同一套检索和权限边界。
- 答案记录可追加、可复现，便于离线评测。

### 9.3 先看哪些类

| 顺序 | 类 | 作用 | 重点 |
| --- | --- | --- | --- |
| 1 | `.../controller/rag/RagController.java` | RAG 页面 API | upload/import/search/answer/wiki sync |
| 2 | `.../service/impl/RagIngestionServiceImpl.java` | 文档解析入库 | PDF/Word/Text -> reader -> clean -> split |
| 3 | `.../rag/RagIndexer.java` | ES 索引写入 | dense + summary sparse、批量写、旧 chunk 清理 |
| 4 | `.../rag/RagTextUtils.java` | 文本清洗和切片工具 | 代码块保护、目录/低质量过滤、SHA-256 去重 |
| 5 | `.../service/impl/IntelligentRetrievalServiceImpl.java` | 三路召回 + RRF | BM25/sparse/kNN、降级、父文档去重 |
| 6 | `.../rag/RagAccessControl.java` | 读写边界 | 读取共享、修改按 owner/管理员 |
| 7 | `.../service/impl/RagAnswerServiceImpl.java` | 统一问答 | MODEL/AGENT 两种模式、引用 prompt、回答记录 |
| 8 | `.../service/RagAnswerRecordService.java` | 答案事实记录 | queryId、引用、耗时、token、模型/Agent |
| 9 | `.../tool/rag/RagIntelligentRetrievalTool.java` | Agent 检索工具 | RuntimeContext userId、格式化成证据 |
| 10 | `.../tool/rag/RagDocumentProcessingTool.java` | Agent 文档入库工具 | 当前用户归属、URL/路径导入 |
| 11 | `md-platform-frontends/.../pages/KnowledgeDocumentsPage.vue` | 文档管理 UI | 列表、详情、分片、删除、上传 |
| 12 | `md-platform-frontends/.../pages/KnowledgeAssistantPage.vue` | 知识问答 UI | 检索问答、引用和轨迹 |

### 9.4 入库链路

```text
RagController.upload/import
  -> RagIngestionServiceImpl
       -> PDFReader / WordReader / TextReader
       -> AiTool.cleanText
       -> RagTextUtils.splitText
  -> RagIndexer.index
       -> standardClean + toc/low-quality/duplicate filter
       -> summary sparse vector
       -> per-chunk dense vector
       -> ES bulk index doc_vector
       -> 新 chunk 成功后才清理同 parentDocId 旧 chunk
```

### 9.5 检索链路

```text
query
  -> embeddingService.getVectorByText(query)
       ├─ 失败：降级纯 BM25
       └─ 成功：
            ├─ BM25(title^2, content, summary)
            ├─ sparse vector(summarySparse)
            └─ kNN(contentDense)
  -> CompletableFuture 并行
  -> RRF: sum(1 / (k + rank))
  -> 按 parentDocId 限制每篇最多 N 个 chunk
  -> TopN RagSearchHit
```

### 9.6 问答链路

```text
RagAnswerServiceImpl.answer
  -> retrieval.search
  -> 组装带编号的系统资料 prompt
  -> MODEL:
       DbModelFactory 解析明确的 modelRef
       直接调用模型
     AGENT:
       ChatStreamService.chat/evaluate
       复用 Agent 权限、工具、Trace 和会话
  -> 解析回答
  -> append md_rag_answer_record
  -> 返回 queryId / 引用 / 耗时 / token
```

### 9.7 关键不变量

1. 父文档 ID 稳定，列表按 `parentDocId` 折叠，chunk 不冒充文档。
2. 新批次带 `syncRunId`，先写新 chunk，再清理旧 chunk；清理失败不能反向判整次入库失败。
3. embedding 失败时降级 BM25，而不是整个检索不可用。
4. 三路结果按 chunk id 累加 RRF 分数，同一父文档限制 chunk 数，避免长文档霸榜。
5. RAG 读取当前是平台内共享；删除仍校验 owner 或管理员。
6. 标准问答必须显式传 `modelRef` 或 `agentId`，不静默使用默认模型，保证评测变量可固定。
7. RAG AGENT 当前是“平台检索一次 + Agent 生成”，不是自主多次检索的 Agentic RAG。

### 9.8 思维导图

```mermaid
mindmap
  root((RAG))
    Ingestion
      RagController
      PDF / Word / Text
      RagTextUtils
      clean / split / dedupe
      RagIndexer
    Index
      doc_vector
      contentDense
      summarySparse
      parentDocId
      syncRunId
    Retrieval
      BM25
      sparse vector
      dense kNN
      parallel futures
      RRF merge
      parent document diversify
      BM25 fallback
    Answer
      MODEL mode
      AGENT mode
      citation prompt
      md_rag_answer_record
    Access
      shared read
      owner/admin delete
      userId from JWT/RuntimeContext
    Tools
      intelligent-retrieval
      rag-document-processing
      wiki-sync
```

### 9.9 面试怎么讲

**业务问题**：企业知识分散在文档、Wiki 和业务资料里，单纯向量检索对专有名词和精确匹配不稳定，答案也需要可追溯引用。

**方案**：文档解析后做清洗和切片，写入稠密向量和摘要稀疏向量；查询时并行做 BM25、稀疏和 kNN，用 RRF 融合并按父文档去重；问答统一由服务端完成检索、Prompt、生成和引用记录。

**亮点**：检索降级、父文档去重、代码块保护、低质量 chunk 过滤、答案记录可复现，页面和 Agent 工具共享同一套检索。

**边界**：当前文档读取是平台共享，不是完整文档级 ACL；RAG AGENT 不是 Agentic RAG；ES 不可用时检索和问答不可用。

**追问准备**：

- 为什么用 RRF？三路分数尺度不同，直接加权需要调参；RRF 只用排名，鲁棒且容易解释。
- 为什么稀疏向量用摘要而不是每个 chunk？摘要代表整篇文档主题，弥补 chunk 级语义碎片；同一父文档还要限制 chunk 数。
- 如何避免旧 chunk 和新 chunk 混在一起？先写新批次，成功后按 `parentDocId + syncRunId` 删除旧批次。
- 如何评测 RAG？复用 `answerForEvaluation`，检查答案、引用、来源、无答案拒答和耗时 token。

---

## 10. 质量评测

### 10.1 一句话定位

评测不是一个“LLM 打分接口”，而是一套把真实 Agent/RAG/工作流执行变成可比较、可解释、可回归的质量闭环：Case 定义输入和规则，Run 固定目标与版本，Result 保存证据和判定。

### 10.2 最终目标

- Agent、RAG、Workflow 共用统一的 Case/Run/Result 模型。
- 评测复用真实执行链路，而不是直接调模型“模拟 Agent”。
- 不只看最终答案，还看工具选择、工具顺序、Skill、子 Agent、来源、引用、步数和耗时。
- 确定性规则决定通过率；LLM Judge 先作为影子结果，不直接阻断发布。
- 同一批 Case 可以换 Agent、Prompt、模型版本重复运行，并能对比差异。

### 10.3 先看哪些类

| 顺序 | 类 | 作用 | 重点 |
| --- | --- | --- | --- |
| 1 | `.../controller/evaluation/EvaluationController.java` | 评测 API | Case CRUD、Run 创建/取消/对比、目标权限 |
| 2 | `.../evaluation/EvaluationCaseService.java` | Case 管理 | 维度、target/expected/checks、批量导入 |
| 3 | `.../evaluation/EvaluationRunService.java` | Run 管理 | 目标快照、异步启动、聚合、取消、compare |
| 4 | `.../evaluation/EvaluationTargetResolver.java` | 目标规范化 | 显式 type、维度/目标矩阵、Agent 类型校验 |
| 5 | `.../evaluation/EvaluationExecutor.java` | 串行执行 | Agent/RAG/Workflow 分发、证据采集、超时 |
| 6 | `.../evaluation/EvaluationCheckEvaluator.java` | 确定性检查 | 答案、工具、Skill、子 Agent、来源、引用、步数 |
| 7 | `.../evaluation/EvaluationJudgeService.java` | 影子 LLM Judge | 显式 `LLM_RUBRIC`、JSON 解析、失败不阻断 |
| 8 | `.../evaluation/EvaluationExecutionEvidence.java` | 执行证据 | answer/traceRunId/tools/skills/sources/耗时/token/extra |
| 9 | `.../evaluation/EvaluationSchemaStore.java` | 自动建表 | 三张评测表 |
| 10 | `md-platform-frontends/.../features/evaluation/schema.ts` | 前端规则矩阵 | 维度 -> 目标类型 -> 检查类型 -> 参数 |
| 11 | `md-platform-frontends/.../pages/EvaluationPage.vue` | 评测工作台 | Case 创建、Run 执行、详情、对比 |

### 10.4 三层数据模型

```text
Case
  - dimensions[]
  - input
  - target
  - expected
  - checks[]
  - tags[]

Run
  - caseIds[]
  - target override
  - judgeModelRef
  - baselineRunId
  - 目标/版本快照
  - 状态、通过数、失败数

Result
  - caseId
  - passed
  - traceRunId / ragQueryId
  - answer
  - evidence
  - checks
  - judge
  - elapsed / retrieval / generation
  - inputTokens / outputTokens
```

### 10.5 执行链路

```text
EvaluationController.createRun
  -> 校验目标资源权限
  -> EvaluationRunService.create
       -> 快照 Agent/Prompt/Model/Workflow 版本
       -> 状态 PENDING
       -> executor.startAsync()
  -> EvaluationExecutor.execute
       -> 逐 Case 串行
       -> TargetResolver.normalize
       -> AGENT/HARNESS_AGENT -> ChatStreamService.evaluate()
       -> RAG MODEL/AGENT      -> RagAnswerService.answerForEvaluation()
       -> WORKFLOW             -> WorkflowEngine.run()
       -> 收集 Trace 证据
       -> CheckEvaluator.evaluate()
       -> JudgeService.judge() 影子结果
       -> 保存 Result，更新 Run
  -> 聚合通过率、P95、token
  -> compare baseline
```

### 10.6 为什么评测必须复用真实链路

直接调模型只能评“模型回答得像不像”，无法评：

- Agent 是否调用了正确工具；
- 工具调用顺序是否正确；
- Skill 是否被加载；
- 子 Agent 是否派发、是否完成、是同步还是异步；
- RAG 是否召回了正确来源；
- 引用编号是否有效；
- 实际耗时、token 和 Trace 是否与线上一致。

因此 Agent Case 走 `ChatStreamService.evaluate()`，RAG Case 走 `RagAnswerService.answerForEvaluation()`，Workflow Case 走 `WorkflowEngine.run()`。

### 10.7 确定性规则与 LLM Judge 的分工

```text
确定性 Check：
  EXECUTION_SUCCESS
  ANSWER_CONTAINS / ANSWER_NOT_CONTAINS
  TOOL_REQUIRED / TOOL_FORBIDDEN / TOOL_SEQUENCE
  SKILL_REQUIRED / SKILL_FORBIDDEN
  SUBAGENT_REQUIRED / SUBAGENT_FORBIDDEN / SUBAGENT_SEQUENCE
  MAX_SUBAGENT_COUNT / SUBAGENT_COMPLETED / SUBAGENT_MODE_REQUIRED
  MAX_STEPS / MAX_ELAPSED_MS
  SOURCES_INCLUDE / SOURCES_NOT_INCLUDE
  CITATIONS_VALID
  EXPECT_NO_ANSWER
```

LLM Judge 只在显式配置 `LLM_RUBRIC` 时运行，结果写入 `judge`，标记 `shadow=true`，不参与本轮通过率。这样避免未校准的模型判断直接阻断发布。

### 10.8 关键不变量

1. Case 的评测维度可以多选，规则必须显式归属维度。
2. 目标必须显式带 `type`，不能从 `agentId/modelRef` 猜执行方式。
3. 普通 `AGENT` 只接受 REACT，`HARNESS_AGENT` 只接受 HARNESS。
4. 每个 Case 使用独立 session，Trace 来源标记为 `evaluation`。
5. 当前一次 Run 串行执行，避免第一版并发放大模型、工具和知识库成本。
6. Run 保存目标、Prompt、模型、工具、Skill、MCP 和版本快照，保证结果可比较。
7. 确定性检查失败即 Case 失败；LLM Judge 是影子结果。

### 10.9 思维导图

```mermaid
mindmap
  root((质量评测))
    Case
      dimensions
      input
      target
      expected
      checks
    Run
      target override
      version snapshot
      judgeModelRef
      baselineRunId
      serial execution
    Execute
      AGENT / HARNESS_AGENT
      RAG MODEL / AGENT
      WORKFLOW
      independent session
      Trace evidence
    Check
      answer
      tools
      skills
      subagents
      sources
      citations
      steps / latency
    Judge
      LLM_RUBRIC
      shadow
      JSON parse
      no gating
    Output
      pass rate
      dimension stats
      compare
      P95 / tokens
```

### 10.10 面试怎么讲

**业务问题**：Agent 上线后，Prompt、模型、工具和知识库都在变化，只看用户主观反馈无法判断是否真的变好，也无法定位是召回、工具还是编排退化。

**方案**：用 Case/Run/Result 三层模型；目标显式化并快照版本；执行时复用真实 Agent/RAG/Workflow 链路；从 Trace 收集答案、工具、Skill、子 Agent、来源和 token；确定性规则决定通过率，LLM Judge 先做影子。

**亮点**：不是“让 LLM 打个分”，而是可解释的证据链；能评工具顺序、子 Agent 和引用；Run 之间可比较；影子 Judge 降低误判风险。

**边界**：独立 `MODEL` 目标在 Executor 中尚未开放；RAG Agentic 仍是后续阶段；当前串行执行；LLM Judge 不参与通过率。

**追问准备**：

- 如何评子 Agent？Harness 目标可等待子 Trace，检查派发、数量、顺序、完成状态和同步/异步模式。
- 如何避免成本爆炸？一次 Run 串行；Case 显式选择目标；Judge 只对显式规则运行；后续可做受控并发和配额。
- 如何定位通过率下降？对比 Run 的维度通过率、失败 Check、Trace 工具/Skill/子 Agent、来源和 token 差异。
- 为什么每个 Case 独立 session？避免前一个 Case 的上下文污染后一个 Case，保证结果可复现。

---

## 11. 定时任务

### 11.1 一句话定位

Quartz 只负责“什么时候触发”，平台负责“触发后执行什么”。实际执行必须统一经过 `AgentManager.stream()`，因此定时任务同样具备权限、Sandbox、StateStore、审批和 Trace 语义。

### 11.2 先看哪些类

| 顺序 | 类 | 作用 | 重点 |
| --- | --- | --- | --- |
| 1 | `.../controller/schedule/ScheduleController.java` | 任务定义 API | 创建、更新、启停、校验、立即运行 |
| 2 | `.../controller/schedule/ScheduleRunController.java` | 运行记录 API | 分页、详情、恢复 |
| 3 | `.../schedule/ScheduleAdminService.java` | 任务定义编排 | 校验、配额、事务后同步 Quartz |
| 4 | `.../schedule/QuartzScheduleBackend.java` | Quartz 适配 | cron / fixed rate / fixed delay、misfire |
| 5 | `.../schedule/PlatformAgentQuartzJob.java` | Quartz 到平台桥接 | 只委托执行服务 |
| 6 | `.../schedule/ScheduleExecutionService.java` | 定时执行 | 并发策略、会话策略、超时、审批、终态 |
| 7 | `.../tool/schedule/AgentScheduleTool.java` | Agent 原生 schedule 工具 | 和页面共用同一套管理服务 |
| 8 | `md-platform-frontends/.../pages/SchedulesPage.vue` | 调度 UI | 列表、启停、运行记录 |
| 9 | `md-platform-frontends/.../components/schedules/ScheduleEditorDrawer.vue` | 任务编辑器 | cron/fixed rate/fixed delay、时区和会话策略 |

### 11.3 执行链路

```text
Quartz Trigger
  -> PlatformAgentQuartzJob
  -> ScheduleExecutionService.executeScheduled()
  -> createRun()
  -> executeRun()
  -> AgentManager.stream()
  -> 权限 / Sandbox / StateStore / Trace
  -> finish(SUCCEEDED / FAILED / SKIPPED / TIMEOUT / ORPHANED)
```

### 11.4 关键设计

- **事务后同步 Quartz**：先提交数据库定义，再同步触发器，避免数据库回滚但 Quartz 已经生效。
- **启动对账**：`reconcileAll()` 把已启用/暂停任务重新同步到 Quartz，修复数据库与调度器漂移。
- **并发策略**：`SKIP` 用活动锁键避免同任务重叠；`PARALLEL` 允许并发。
- **会话策略**：`PER_RUN`、`SAME_DAY`、`STABLE` 控制是否复用上下文。
- **审批处理**：定时任务遇到需要人工确认的工具调用时直接失败为 `APPROVAL_REQUIRED`，不能无人值守地等待。
- **固定延迟**：执行结束后重新计算下一次 fixed-delay，避免上一轮超时后堆积。
- **孤儿回收**：进程失联或超时后，将长期 RUNNING 记录标记为 `ORPHANED`。

### 11.5 思维导图

```mermaid
mindmap
  root((定时任务))
    Definition
      ScheduleAdminService
      validation
      quota
      state
    Trigger
      QuartzScheduleBackend
      cron
      fixed rate
      fixed delay
      misfire
    Bridge
      PlatformAgentQuartzJob
      ScheduleExecutionService
    Execution
      AgentManager.stream
      permissions
      sandbox
      state
      trace
    Policies
      SKIP / PARALLEL
      PER_RUN / SAME_DAY / STABLE
      timeout
      approval required
    Reliability
      afterCommit sync
      reconcileAll
      orphan recovery
```

### 11.6 面试怎么讲

**业务问题**：定时任务不能只写一个 `@Scheduled`，否则多副本会重复执行，而且绕过 Agent 的权限、Sandbox 和 Trace。

**方案**：Quartz 负责集群触发，Job 只做桥接，真正执行走 AgentManager；数据库定义和 Quartz 触发器在事务提交后同步；启动时对账；运行记录有明确终态和孤儿回收。

**追问准备**：

- 多副本会重复执行吗？Quartz Cluster 负责触发，业务侧还有并发策略和活动锁键。
- 定时任务遇到 ASK 工具怎么办？直接标记 `APPROVAL_REQUIRED`，不阻塞无人值守任务。
- 为什么不用简单线程池？需要 cron、misfire、固定频率和集群协调。

---

## 12. 前端控制台与工程化交付

### 12.1 一句话定位

前端不是本项目最核心的技术难点，但它把控制面、Trace、上下文配置、工作区、RAG 和评测从 API 变成了可运营的产品能力。

### 12.2 重点页面与代码

| 能力 | 页面/模块 | 价值 |
| --- | --- | --- |
| 全局导航 | `src/app/router.ts`、`nav.ts`、`platforms.ts` | 多平台统一入口、路由深链、路由冒烟 |
| Chat/SSE | `ChatPage.vue`、`features/chat/useChat.ts` | 流式回答、工具过程、停止、确认、历史 |
| Trace | `TracesPage.vue`、`TraceDetailPage.vue`、`TraceTree.vue` | 调用树、上下文指标、错误定位 |
| 上下文配置 | `AgentDetailPage.vue`、`HarnessContextAdvancedDialog.vue` | 策略配置、高级压缩/裁剪参数 |
| Workspace | `WorkspacePage.vue`、`WorkspaceDetailPage.vue`、`Storage*` | 配置版本、运行态文件只读、存储会话 |
| RAG | `KnowledgeDocumentsPage.vue`、`KnowledgeAssistantPage.vue` | 文档管理、检索问答、引用 |
| 评测 | `EvaluationPage.vue`、`features/evaluation/schema.ts` | Case 表单、规则矩阵、Run/Compare |
| 权限 | `PermissionRulesPage.vue`、`ToolApprovalsPage.vue`、平台角色/用户页 | 规则维护、审批、角色权限 |
| 调度 | `SchedulesPage.vue`、`ScheduleDetailPage.vue` | 任务管理、运行记录 |

### 12.3 前端设计原则

1. 前端权限只做体验，不作为安全边界。
2. SSE 帧契约稳定，首帧 run、末帧 done/error，中间有 heartbeat。
3. 路由深链可刷新、可分享，页面状态不只存在内存。
4. 错误响应必须有可读 body，不能只显示 HTTP 状态码。
5. 复杂配置按领域拆表单，避免直接编辑原始 JSON。
6. 路由冒烟测试覆盖关键页面，防止拆分/重构导致白屏。

### 12.4 工程化交付

12.12 前后还补了部署与交付能力：

- 镜像固定版本，避免 `latest` 漂移。
- `deploy/portable-lite` 提供轻量发布工具。
- Gateway 路由、IAM JWKS、域名迁移和 CORS 配置持续校正。
- 前后端仓库拆分后，部署仍按统一入口和统一前缀组织。

面试时这部分适合讲“如何把平台真正交付到环境”，不宜喧宾夺主。

### 12.5 思维导图

```mermaid
mindmap
  root((前端与交付))
    Router
      multi platform
      deep links
      route smoke
    Chat
      SSE
      heartbeat
      stop / confirm
    Governance
      agent detail
      context config
      permission rules
      tool approvals
    Observability
      trace list
      trace tree
      overview
      analytics
    Knowledge
      documents
      assistant
      citations
    Evaluation
      case schema
      run detail
      compare
    Delivery
      images
      portable-lite
      gateway routes
      domain / CORS
```

---

## 13. 面试项目表达：从“做了什么”升级为“为什么这样做”

### 13.1 90 秒项目介绍模板

> 我参与的是一个企业级 Agent 平台，目标不是做一个模型调用 Demo，而是把 Agent 变成可发布、可隔离、可审计、可评测的运行时。平台的控制面用 MySQL 管理 Agent、Prompt、模型、Skill、MCP 和工具组，发布后热装配实例。执行层统一从 `AgentManager.stream()` 进入，通过 MySQL 租约保证同一会话串行，支持取消、审批暂停和跨 Pod 恢复。上下文方面，REACT 用平台守卫保证有界，HARNESS 使用官方压缩和记忆体系。文件执行放在 Kubernetes Sandbox，工作区快照进 TOS，状态指针留在 MySQL。权限上分成平台准入、API 能力、资源使用和工具规则四层。最后通过 Trace、Prometheus 和评测体系形成可观测和可回归的闭环。

### 13.2 5 分钟主链路讲法

1. **业务背景**：Agent 从 Demo 进入生产后，真正的问题是治理、隔离、可靠性和质量。
2. **控制面**：数据库定义 -> Resolver -> Builder -> Manager，发布后定向热装配。
3. **执行面**：Chat SSE -> AgentManager -> Coordinator -> 模型/工具/Sandbox。
4. **可靠性**：同会话租约、取消、审批、孤儿回收。
5. **上下文与工作区**：REACT 有界，HARNESS 收敛；Sandbox 执行，TOS 快照。
6. **权限与观测**：五层权限、Trace、Metrics、概览。
7. **质量闭环**：RAG 和评测复用真实链路，证据驱动。
8. **取舍与演进**：当前是单平台、串行评测、受限表达式，下一步是多租户、配额、并发和更细 ACL。

### 13.3 STAR 故事卡

#### 故事 A：同会话重复执行与 Pod 失联

- **Situation**：Agent 对话是长任务，用户可能重复提交，服务也可能重启或多副本部署。
- **Task**：保证同一 `(agent,user,session)` 同一时刻只有一个执行者，并且失败后不永久锁死。
- **Action**：MySQL `uk_active_session` 抢执行；Coordinator 心跳续租；过期租约回收为 `ORPHANED/CANCELLED`；取消幂等进入 `CANCEL_REQUESTED`。
- **Result**：跨副本串行、重启可恢复、取消可审计，避免重复修改同一会话。
- **可讲关键词**：租约、心跳、条件更新、owner token、终态。

#### 故事 B：上下文无限增长

- **Situation**：长会话和工具结果导致上下文爆炸，模型报 overflow，成本不可控。
- **Task**：给 REACT 一个有界策略，同时不破坏 HARNESS 官方记忆体系。
- **Action**：Resolver 统一最终策略；REACT 裁工具结果、删旧轮次、截断文本、overflow 重试一次并同步 State；HARNESS 接官方 Compaction/Memory/Eviction；Trace 记录指标。
- **Result**：REACT 有硬上界，HARNESS 可收敛，线上能解释每次裁剪。
- **可讲关键词**：只守不记、官方收敛、State 同步、历史事实不重写。

#### 故事 C：Agent 文件执行隔离

- **Situation**：HARNESS 需要 shell 和文件能力，不能让它在宿主机裸跑；会话结束后文件还要保留。
- **Task**：做隔离执行、跨 Pod 串行、快照恢复和配置版本化。
- **Action**：Kubernetes Sandbox + TOS 快照 + MySQL StateStore；MySQL 租约锁；配置正文 TOS revision，MySQL 存指针；同步中间件按 revision 注入。
- **Result**：运行热文件、配置、状态、证据四层分离，路径/超时/大小边界明确。
- **可讲关键词**：PVC、TOS、revision marker、snapshot、path guard。

#### 故事 D：权限变更与人工审批

- **Situation**：平台用户能看见资源，但不能随便使用；危险工具需要人工批准；规则变更后旧会话不能继续用旧权限。
- **Task**：做平台、资源、工具和审批四层授权。
- **Action**：JWT + 网关准入；平台权限 + 数据角色；Agent 调用链递归校验；工具规则编译为 PermissionContext；ASK 生成 `md_agent_confirmation`；条件消费恢复原会话。
- **Result**：读和用分离，审批不可篡改，规则变更旧会话同步。
- **可讲关键词**：platform_permissions、data role、recursive dependency、ALLOW/ASK/DENY、parameter snapshot。

#### 故事 E：RAG 与评测闭环

- **Situation**：知识库问答效果受召回、切片、Prompt 和模型共同影响，无法只看最终答案定位问题。
- **Task**：让检索可解释，让评测可复现。
- **Action**：BM25 + sparse + kNN + RRF；父文档去重；统一 answer pipeline；评测复用真实 Agent/RAG 链路；从 Trace 收集工具、来源、引用和 token；确定性 Check + 影子 Judge。
- **Result**：能区分检索退化、生成退化和工具/编排退化。
- **可讲关键词**：RRF、parentDocId、syncRunId、Evidence、shadow judge、compare。

---

## 14. 高频面试问答

### Q1：为什么 Agent 平台不能只做一个 `/chat` 接口？

因为生产问题不只在模型调用，还包括定义发布、权限、上下文、Sandbox、状态、取消、审批、观测和评测。`/chat` 只是入口，真正复杂的是运行时治理。

### Q2：为什么要区分控制面和运行面？

控制面存定义和版本，变化频率低、需要发布和回滚；运行面存实例和执行状态，变化频率高、需要租约和并发控制。混在一起会导致数据库定义和运行实例互相污染。

### Q3：Agent 发布后如何做到不重启？

`ControlPlanePublishService` 先落库并失效读模型，再找引用方，逐个 `AgentManager.reloadIfPresent()`。Builder 成功后才替换旧实例。

### Q4：为什么回滚不立即生效？

回滚是“把旧快照写成新草稿”，线上仍是当前已发布版本；必须再次发布才生效，避免误操作直接影响生产。

### Q5：如何保证同一会话不被两个请求同时执行？

MySQL 执行表对 `(agent,user,session)` 建活跃唯一键。一个请求 insert 成功后，另一个拿 DuplicateKey；过期租约可被条件更新回收。

### Q6：租约丢失后怎么办？

Coordinator 心跳续租失败会触发本地 Agent interrupt；新副本在租约过期后接管。旧 owner 的收尾更新会被 owner 条件拒绝，避免覆盖新 owner。

### Q7：取消为什么要两阶段？

`CANCEL_REQUESTED` 表示已收到停止命令，`CANCELLED` 表示执行方确认停止。两阶段能区分“用户点了停止”和“执行真的停止”。

### Q8：审批参数为什么不放前端？

前端可被篡改。工单保存服务端 `ToolUseBlock` 快照，审批只能 allow/deny，恢复时仍用原参数和原申请人身份。

### Q9：REACT 和 HARNESS 的上下文策略为什么不同？

REACT 目标是“有界不记忆”，实现轻量、可控；HARNESS 有长任务、文件和工作区，需要官方压缩、记忆和工具结果驱逐，平台只做配置和观测。

### Q10：如何防止上下文裁剪后下一轮反弹？

裁剪后同时更新 `ReasoningInput` 和 `AgentState.contextMutable()`；Trace 记录本次裁剪结果，但历史 run 不被当前配置重写。

### Q11：Sandbox 如何防止路径逃逸？

Runtime 将所有路径归一化为 workspace 相对路径，拒绝 `..` 和控制字符；写入还检查路径组件中的符号链接；执行目录固定 `/workspace`。

### Q12：为什么工作区配置不直接放 MySQL？

配置正文可能较大且需要版本历史和 diff；TOS 适合不可变对象，MySQL 保存指针、版本、checksum 和审计更合适。

---

### Q13：如何保证配置修改后下一次 Agent 调用生效？

`WorkspaceConfigSyncMiddleware` 在 Sandbox 获取后读取 revision marker，不一致就从 TOS 上传当前配置，成功后写 marker；同步失败中止调用。

### Q14：平台权限和数据角色有什么区别？

平台权限回答“能不能做这类操作”，如 `agent:use`；数据角色回答“能不能使用/修改这个具体 Agent 及其依赖”。只有平台权限不够。

### Q15：为什么 Agent 调用要递归校验依赖？

只校验 Agent 本身会让用户通过一个有权限的 Agent 间接使用未授权的 Prompt、Model、Tool 或子 Agent，形成越权链。

### Q16：工具规则和 RBAC 为什么要分开？

RBAC 管人和 API 能力；工具规则管 Agent 执行某个工具时是否 ALLOW/ASK/DENY。二者在审批处汇合，但生命周期和语义不同。

### Q17：规则改了旧会话怎么办？

`RuleContextCompiler` 发布最新上下文，`AgentManager.stream()` 在调用前比较并替换旧会话的 `PermissionContext`，避免旧状态长期覆盖新规则。

### Q18：RAG 为什么要三路召回？

BM25 擅长精确词和专有名词，稀疏向量擅长主题匹配，稠密向量擅长语义相似。三路并行后用 RRF 融合，比单路更稳。

### Q19：为什么要按 parentDocId 去重？

长文档会产生很多 chunk，共享摘要向量可能让同一篇文档占满 TopN。按父文档限制 chunk 数，保证结果多样性。

### Q20：评测为什么复用真实执行链路？

因为我们要评的是 Prompt + 工具 + Skill + 子 Agent + RAG + 工作流的组合效果，不是单独评基模。只有真实链路才能产生工具序列、来源、引用和 Trace 证据。

### Q21：LLM Judge 为什么不直接决定通过？

未校准的模型判断不稳定。当前先用确定性规则保证可解释和可回归，LLM Judge 作为影子结果，等人工校准后再考虑参与门禁。

### Q22：Trace 为什么允许丢弃？

观测是旁路，不能因为数据库慢把业务拖死。队列有界、满时丢弃并计数，配合 alert 和容量治理；执行状态则必须同步可靠。

### Q23：requestId 和 runId 有什么区别？

requestId 标识一次 HTTP 请求链路，可跨 Gateway/Agent/异步线程；runId 标识一次 Agent 执行，是 Trace 和租约的主键。二者可以关联，但语义不同。

### Q24：平台以后如何扩展到多租户/高并发？

把当前单平台资源隔离扩展为 tenant/workspace 维度；Sandbox 调度增加配额和优先级；Trace 和评测队列引入背压/限流；权限模型增加租户和文档级 ACL；评测从串行改为受控并发。

---

## 15. 故障排查速查表

| 现象 | 优先看 | 可能原因 | 对应设计 |
| --- | --- | --- | --- |
| 页面一直转圈 | run 终态、errorCode、租约 | 执行异常未收口、SSE 断连、租约丢失 | Coordinator + Trace 终态 |
| 同一会话提示已在执行 | `RunAlreadyActiveException`、活跃执行行 | 上一个 run 未完成或租约未过期 | `uk_active_session` |
| 取消后仍执行 | `CANCEL_REQUESTED`、owner、interrupt 日志 | 取消请求未轮询、执行线程未响应 | 取消轮询 + interrupt |
| 上下文突然变大 | `contextTokensBefore/After`、budget | 工具结果过大、配置错误、HARNESS 未压缩 | ContextTelemetry |
| Trace 缺节点 | archive queue depth、dropped tasks | Trace 写库慢、队列满 | AsyncTraceStore 指标 |
| Sandbox 文件丢失 | state snapshot id、TOS object | 快照未上传、恢复失败、配置同步失败 | TOS + StateStore |
| 用户看不到资源 | JWT platform、平台权限、data role | 准入/权限/资源授权缺失 | 五层权限 |
| 用户能看见但不能调用 | 缺失资源列表 | 依赖 Prompt/Model/Tool 未授权 | 递归调用链校验 |
| RAG 召回差 | query embedding、三路结果、RRF 分数 | embedding 失败、索引过期、chunk 质量差 | BM25 fallback + 文档重同步 |
| 评测结果不可比 | Run target 快照、Case checks、session | 目标版本漂移、上下文污染、规则变化 | 版本快照 + 独立 session |
| 定时任务重复跑 | Quartz cluster、并发策略、活动锁 | misfire、多副本、上一轮未结束 | Quartz + SKIP 锁 |
| 审批无法恢复 | confirmation 状态、过期时间、消费记录 | 工单已消费/过期/多副本竞争 | 条件更新 + TTL |

---

## 16. 推荐代码 Review 节奏

### 16.1 两小时核心路线

1. 控制面与装配：20 分钟。
2. Chat/SSE 与运行可靠性：25 分钟。
3. 上下文管理：25 分钟。
4. Trace 与可观测：20 分钟。
5. 选一个方向深入：Sandbox / RAG / 评测：30 分钟。

### 16.2 四小时完整路线

1. 两小时核心路线。
2. 权限系统 30 分钟。
3. Sandbox + Workspace 30 分钟。
4. RAG 30 分钟。
5. 评测 30 分钟。
6. 定时任务、前端和部署 20 分钟。

### 16.3 一天的深挖路线

- 上午：控制面、运行时、上下文、Sandbox。
- 下午：权限、RAG、评测、观测。
- 晚上：按面试题主动回忆，画出三张图：
  1. Agent 执行主链路。
  2. Sandbox/Workspace 生命周期。
  3. RAG/评测证据链。

---

## 17. 提交与能力索引

| 日期 | 提交/主题 | 能力 | 建议先看 |
| --- | --- | --- | --- |
| 12-03 | 初始导入/前端拆分/安全模块/RBAC | 平台底座、权限 | `JwtService`、`PlatformAuthorityConverter`、`RbacService` |
| 12-03 | Agent 工具组与权限规则 | 工具权限 | `RuleContextCompiler`、`PermissionRuleAdminService` |
| 12-04 | run 状态机/租约/取消 | 运行可靠性 | `AgentRunCoordinator`、`MyBatisAgentRunExecutionStore` |
| 12-04 | 待审批工单持久化 | HITL | `MyBatisPendingConfirmationStore`、`ChatStreamService` |
| 12-04 | REACT 上下文守卫生效 | 上下文 | `ReactContextGuardMiddleware` |
| 12-04 | 上下文策略配置/生效/遥测 | 上下文 | `ContextPolicyResolver`、`ContextTelemetry` |
| 12-05 | Sandbox Java 21 SOP | Sandbox | `sandbox-runtime/server.py`、`SandboxProperties` |
| 12-06 | HARNESS 默认沙箱持久化 | Sandbox | `MysqlSandboxExecutionGuard`、`TosRemoteSnapshotClient` |
| 12-06 | TOS 工作区配置 CRUD | Workspace | `WorkspaceConfigService`、`WorkspaceConfigSyncMiddleware` |
| 12-06 | OBS-03~06 | 可观测 | `RequestContextWebFilter`、`AsyncConfig`、`AsyncTraceStore` |
| 12-07 | Quartz 调度 | 定时任务 | `ScheduleAdminService`、`ScheduleExecutionService` |
| 12-08 | 本地工作区直连 | Workspace | `WorkspaceAdminService`、`WorkspacePathGuard` |
| 12-09 | 工作区状态治理与运行参数 | 稳定性 | `WorkspaceRuntimeService`、`PlatformRuntimeProperties` |
| 12-10 | RAG 接入与统一回答 | RAG | `RagIndexer`、`IntelligentRetrievalServiceImpl`、`RagAnswerServiceImpl` |
| 12-11 | RAG 评测与 Trace 上下文 | 评测 | `EvaluationExecutor`、`EvaluationCheckEvaluator` |
| 12-12 | 共享资源读取与数据使用授权 | 权限 | `DataRoleAccessService`、`ResourceAccessAuthorizer` |
| 12-12 | RAG 文档访问与入库优化 | RAG | `RagAccessControl`、`RagTextUtils`、`RagIndexer` |

---

## 18. 面试前的“不要过度承诺”清单

面试时可以把设计讲清楚，但不要把以下能力说成已经完全实现：

- **不是完整多租户**：当前主要是统一平台 + 平台成员 + 数据角色，站点/租户维度仍需扩展。
- **不是完整文档级 ACL**：RAG 当前读取共享，owner 主要约束删除/维护。
- **不是 Agentic RAG**：当前 RAG AGENT 是一次平台检索 + Agent 生成，尚未做自主多轮检索计划。
- **不是所有评测都并发**：当前 Run 串行执行，避免成本放大。
- **不是所有 Judge 都参与门禁**：LLM Judge 当前是影子结果。
- **不是所有 Trace 都保证不丢**：异步归档队列满会丢弃并计数，业务 Trace 允许旁路失败。
- **不是 HARNESS 内部完全可观测**：压缩次数等框架内部指标当前拿不到，只能看 Token 估算和配置策略。
- **不是任意策略表达式**：工具 `ruleContent` 是受限 key=value 语法，不是脚本引擎。
- **不是所有服务都统一 Prometheus**：当前 Agent 暴露更完整，其他服务仍在补齐。

---

## 19. 补充：官方 HarnessAgent 上下文管理、压缩与记忆机制

> 版本基准：`io.agentscope:agentscope-harness:2.1.0-beta2`。本节不是根据平台文档推测，而是结合当前 Maven 依赖中的 Harness jar，核验 `HarnessAgent`、`HarnessContextBuilder`、`WorkspaceContextMiddleware`、`CompactionMiddleware`、`ConversationCompactor`、`MemoryFlushMiddleware`、`MemoryFlushManager`、`MemoryMaintenanceMiddleware`、`MemoryConsolidator`、`ToolResultEvictionMiddleware` 等类后整理。  
> 需要区分三层：**官方 Harness 的内部机制**、**平台通过 `ConfigurableAgentBuilder` 传入的参数**、**平台 Trace 能观测到的范围**。

### 19.1 一句话理解

官方 HARNESS 不是“一个压缩器”，而是一套分层上下文治理机制：

```text
当前会话 State
  -> 工作区材料注入（AGENTS.md / MEMORY.md / knowledge / runtime state）
  -> 超大工具结果驱逐
  -> 上下文材料按预算选择
  -> 历史消息裁剪 / 摘要压缩
  -> 工具调用与结果配对校验
  -> 最终模型请求

会话完成后
  -> Memory Flush：把当前对话提取到当天 daily ledger
  -> Memory Maintenance：把 daily ledger 合并成 MEMORY.md
  -> 下一次请求再读取 MEMORY.md，并通过 memory_search/memory_get 按需召回
```

最重要的区分：

```text
AgentState.contextMutable：当前会话短期记忆
Compaction summary：当前会话的有损压缩摘要
Tool result eviction：把大工具结果转存成文件，上下文只留预览
MEMORY.md：跨会话的 curated long-term memory
memory/YYYY-MM-DD.md：自动 flush 的追加式日志
```

一句话记忆：

> **State 负责“当前会话记得什么”，Compaction 负责“当前会话怎么变小”，Memory 负责“跨会话留下什么”，Eviction 负责“大工具结果不要塞进上下文”。**

```mermaid
mindmap
  root((官方 HarnessAgent))
    Context Assembly
      AgentState.contextMutable
      WorkspaceContextMiddleware
      HarnessContextBuilder
      ContextManifest
    Reduction
      ToolResultEviction
      ToolResultPrune
      Compaction
      Summary
      OverflowRecovery
    Memory
      MemoryFlush
      DailyLedger
      Consolidation
      MEMORY.md
      memory_search / memory_get
    Invariants
      FlushBeforeCompact
      ToolPairValidation
      KeepLatestUser
      BudgetValidation
```

### 19.2 四类存储与六类上下文对象

| 对象 | 存储位置 | 生命周期 | 作用 |
| --- | --- | --- | --- |
| `AgentState.contextMutable()` | AgentStateStore（本项目生产是 MySQL） | 当前 session/thread | 模型下一轮真正看到的消息历史 |
| `__compaction_summary__` | 仍在 AgentState 的消息列表中 | 当前压缩后的会话 | 代表被替换掉的前缀历史 |
| `MEMORY.md` | Workspace | 跨 session、跨天 | 经过 consolidation 的长期记忆 |
| `memory/YYYY-MM-DD.md` | Workspace | 当天持续追加 | 自动 flush 的原始候选记忆 |
| `memory/.consolidation_state` | Workspace / 分布式 BaseStore | 跨 session | consolidation watermark，标记哪些 daily 内容已被处理 |
| `large_tool_results/...` | Workspace filesystem | 随运行态工作区 | 被驱逐的完整工具结果，模型可再用 `read_file` 读取 |

### 19.3 启动装配：相关中间件的真实顺序

`HarnessAgent.Builder.build()` 里与上下文相关的顺序大致是：

```text
ContextConventionsMiddleware
  -> SandboxLifecycleMiddleware（如有）
  -> AgentTraceMiddleware（如开启）
  -> WorkspaceContextMiddleware
  -> AtPathExpansionMiddleware
  -> MemoryFlushMiddleware
  -> MemoryMaintenanceMiddleware
  -> CompactionMiddleware.overflowRecovery()
  -> RepeatedFailureGuard
  -> HarnessContextBuilder（ModelRequestPreparer）
```

要特别注意两点：

1. **`CompactionMiddleware` 本身不是普通 `onReasoning` 中间件直接串进去的**。Build 时先创建 `compactionHook`，普通压缩由 `HarnessContextBuilder.prepareCandidate()` 调用；额外挂进中间件链的是 `compactionHook.overflowRecovery()`，专门处理模型已经报 context overflow 后的强制重试。
2. **`WorkspaceContextMiddleware` 先收集材料，`HarnessContextBuilder` 后做最终组装**。MEMORY.md、AGENTS.md、knowledge、runtime state 并不是直接拼到 system prompt 末尾，而是先变成 `ContextItem`，再由 ContextBuilder 按预算选择、渲染和校验。

### 19.4 最终请求的装配顺序

官方 `HarnessContextBuilder.compileSnapshot()` 的顺序可以概括为：

```text
1. 读取当前 AgentState 的 canonical history
2. WorkspaceContextMiddleware 注册的材料 + ContextSources.collect() 的运行时材料
3. ToolResultEvictionMiddleware.prepareCandidate()
      -> 把超大工具结果转存，替换成占位符 + 预览
4. 按 ContextSelectionPolicy 从低优先级材料开始省略
      -> memory 先于 knowledge，knowledge 先于其他材料
5. 计算 fixed tokens 和 conversationBudget
6. CompactionMiddleware.prepareCandidate()
      -> 工具参数截断
      -> 工具结果 prune
      -> 必要的话压缩历史前缀
7. 重新 layout，加入 runtime projections / task state / plan state
8. 估算最终 token，校验工具调用与结果是否成对
9. 超过 limit -> ContextBudgetExceededException
10. 校验 State / Task / Plan 是否在构建过程中被并发修改
11. 更新 AgentState.contextMutable()
12. 生成 ContextManifest，供 observer / Trace 使用
```

### 19.5 预算不是只有一个数字

官方有两个容易混淆的预算：

**A. `WorkspaceContextMiddleware.maxContextTokens`**

- 控制工作区材料注入时的预算，尤其是 `MEMORY.md` 的截断；
- `HarnessAgent.Builder` 默认是 `8000`；
- 计算方式大致是：先扣掉 session context、AGENTS.md、knowledge、additional files，再把剩余 token 给 MEMORY.md；
- MEMORY.md 超预算时保留开头和结尾，并插入“memory truncated — use memory_search”提示；
- 这只是“注入材料预算”，不是最终模型请求的完整上下文预算。

**B. `ContextPolicy` / `HarnessContextBuilder.inputLimit()`**

- 控制最终模型请求的输入上限；
- 默认 `maxInputTokens=0`、`reservedOutputTokens=0`、`safetyMarginTokens=0`；
- 实际 limit 约为：

```text
output reserve =
  policy.reservedOutputTokens
  或 min(4096, modelWindow / 8)

safety margin =
  policy.safetyMarginTokens
  或 modelWindow / 50

inputLimit =
  min(
    policy.maxInputTokens,
    modelWindow - output reserve - safety margin
  )
```

- 没有模型窗口时 fallback 为 `64000` 输入 token。

**C. `CompactionConfig` 的 reserved / trigger**

- `CompactionConfig.getReserved()` 默认 `20000`，用于普通 onReasoning 路径的 conversation budget；
- 在 `HarnessContextBuilder` 路径里，传给 compaction 的 conversation budget 是 `inputLimit - fixedTokens`；
- compaction 的触发 token 默认不是固定 160k，而是：

```text
triggerTokens =
  config.triggerTokens > 0
    ? min(config.triggerTokens, conversationBudget)
    : conversationBudget
```

另外默认 `triggerMessages=50`，所以实际上有两个触发维度：

```text
消息数 >= 50
或
历史消息 token >= conversationBudget
```

这比“超过 160k 才压缩”准确得多。

### 19.6 工具结果的两种收敛：Eviction 与 Prune 不是一回事

官方有两个相邻但不同的机制。

#### 19.6.1 Tool Result Eviction：大结果转存到文件

`ToolResultEvictionMiddleware` 默认配置：

```text
maxResultChars = 80000
previewChars = 2000
evictionPath = large_tool_results
```

当工具结果文本超过 `maxResultChars`：

```text
fullText
  -> 写入 large_tool_results/<agent>/<toolCallId>-<hash>
  -> 上下文中的 ToolResultBlock 替换成：
       - 首尾 preview
       - “完整结果已保存到某个路径”
       - “可用 read_file 读取”
       - metadata: agentscope.tool_result_evicted = true
```

特点：

- 做大工具结果的**外置存储**，不是语义摘要；
- 完整内容仍可恢复；
- `memory_search`、`memory_get` 等工具默认不会被驱逐；
- 工具自身如果 `isEvictable=false` 也会被保护；
- 如果写入文件失败，则保持原结果，不会为了省 token 丢掉数据。

#### 19.6.2 Compaction 中的工具结果 Prune：只保留预览

`ConversationCompactor.pruneToolResults()` 默认参数：

```text
protectTokens = 40000
minimumTokens = 20000
maxOutputChars = 2000
```

算法：

```text
从最新消息往旧消息扫描 ToolResultBlock
  -> 最近 40000 token 的工具结果受保护
  -> 其余超过 maxOutputChars 的结果标记为可裁剪
  -> 可裁剪总量 >= 20000 token 才真正执行
  -> 每个结果保留首尾预览
  -> metadata 标记 agentscope.compaction.tool_result_pruned = true
```

特点：

- 这是**有损的上下文裁剪**，不是转存；
- 主要发生在 compaction 前的轻量收敛阶段；
- 如果 prune 后已不超预算，就不一定生成 LLM 摘要；
- `conversationMessages` 没有被修改时返回 empty，避免无意义写 State。

**面试时最容易混淆的一句话：**

> Eviction 是“把大结果搬到文件里”，Prune 是“在上下文里把旧结果变短”。前者保留完整数据，后者只保留预览。

### 19.7 Compaction 的完整算法

`ConversationCompactor.compactStandard()` 的处理顺序很关键：

```text
输入 conversation messages
  -> truncateArgs()
       触发：消息数或 token 达到 TruncateArgsConfig 阈值
       只裁剪较早 assistant 消息里的 ToolUseBlock 参数
  -> pruneToolResults()
       保护最近工具结果，裁剪旧的大结果
  -> 再次判断 shouldCompact()
       不超限：返回 lightweightResult
  -> determineCutoffIndex()
       按 keepTokens 或 keepMessages 计算保留尾部
  -> findSafeCutoffPoint()
       如果 cutoff 落在 TOOL 消息上，向前找到对应 ToolUseBlock
       确保不把工具调用和结果拆开
  -> partitionMessages()
       将历史分成 summaryInput / replacedPrefix / tail
       保留最新 USER 消息
  -> flushBeforeCompact（默认 true）
       对 replacedPrefix 做一次 Memory Flush
       把可能要丢掉的原始信息先写入 daily ledger
  -> summarizePrefix()
       用 auxiliary/compaction model 生成摘要
  -> 校验摘要
       不能 output limited
       不能包含 tool call
       不能为空
  -> 构造 __compaction_summary__ 消息
       metadata 记录 summary 版本、覆盖消息 id、summary model
  -> summary + tail
       如果 candidate token 不小于原 token，拒绝摘要，回退轻量裁剪
  -> 更新 AgentState.contextMutable()
```

#### 19.7.1 摘要消息长什么样

摘要不是简单替换成一段普通文本，而是一个有元数据的消息：

```text
name = __compaction_summary__
metadata:
  context.summary_version = 1
  context.covered_messages = [...]
  context.summary_model = ...
  context.carried_latest_user_id = ...（如有）
```

摘要正文会告诉模型：

- 这是之前对话的压缩背景；
- 应直接继续工作，不要复述摘要；
- 如果保留了 tail，摘要没有看到 tail，tail 中可能已经有摘要认为“待办”的事情完成；
- 最新用户消息可能被原样携带，以保证精确约束不丢失。

#### 19.7.2 最新用户消息为什么特殊

`partitionMessages()` 会寻找最新真实 USER 消息：

- 如果它在 cutoff 之前，会把它移入 tail；
- 如果它是被摘要覆盖的前缀，会记录 `carried_latest_user_id`；
- 合成消息、`__compaction_summary__`、框架注入的 reminder 不算真实用户输入。

这是为了防止压缩把用户刚刚提出的关键约束吞掉。

#### 19.7.3 工具调用配对保护

`findSafeCutoffPoint()` 如果发现 cutoff 落在 `TOOL` 消息上，会：

1. 收集这一组 TOOL 结果里的 tool call id；
2. 向前寻找包含这些 `ToolUseBlock` 的 assistant 消息；
3. 把 cutoff 前移到那条消息。

最终 `HarnessContextBuilder.validateToolPairs()` 还会再校验一次：

- 每个 tool use 必须有对应 result；
- 不能有孤立 tool result；
- 不允许 unresolved tool call。

#### 19.7.4 overflow recovery 是第二道保险

正常路径先通过 `HarnessContextBuilder` 压缩；如果模型仍然返回 context overflow：

```text
CompactionMiddleware.overflowRecovery().onReasoning()
  -> 识别 context_length_exceeded / maximum context / token limit 等错误
  -> LearnedContextWindows 记录真实窗口/溢出信息
  -> 强制构造一个 compact config：
       triggerMessages=1
       keepMessages=根据最近用户轮次计算
       keepTokens=0
  -> 只保留 system / request projection / 最近消息
  -> 强制压缩并重试一次
```

如果重试仍失败，或者 State 在压缩期间被并发修改，就把原错误抛给上层，由平台 Trace 归为 `CONTEXT_OVERFLOW`。

### 19.8 Memory Flush：自动把当前对话提取成每日日志

`MemoryFlushMiddleware` 的核心不是“把 MEMORY.md 再写一遍”，而是把**当前会话中值得跨会话保留的事实**提取到：

```text
memory/YYYY-MM-DD.md
```

#### 19.8.1 触发时机

普通模式：

```text
Agent 一次 run 成功完成（onComplete）
  -> scheduleFlush()
  -> 后台 boundedElastic 线程执行
  -> 不阻塞用户回答
```

关键限制：

- 只在流 `onComplete` 时触发，不是 error/cancel；
- 使用 RuntimeContext 的 userId/sessionId/threadId 生成 conversation key；
- 同一个 key 同时只有一个 flush 在跑；
- 如果同一会话有新 flush 请求，会进入 pending map，新的同 key 任务覆盖旧的 pending；
- 异步 flush 失败只记录日志，不反向影响业务；
- 如果设置了 `agentscope.memory.inlineFlush=true`，则走 `onAgentFinish` 的内联路径，主要用于需要 journal 一致性的场景。

#### 19.8.2 读取什么

`MemoryFlushManager.flushMemories(rc, messages)`：

```text
1. 从 AgentState 读取当前 context
2. 过滤 SYSTEM 消息
3. 过滤 __compaction_summary__ 消息
4. 过滤 <session_context> 合成消息
5. 序列化 USER / ASSISTANT / TOOL 内容
   - tool input 最多 500 字符
   - tool result 每个文本最多 1000 字符
6. 读取 MEMORY.md（只读上下文）
7. 读取当天 daily ledger（只读上下文）
8. 让 memory model 提取“NEW memories”
9. 输出为空或 NO_REPLY 则跳过
10. 只 append 到 memory/YYYY-MM-DD.md
```

注意：自动 flush **只写 daily ledger，不直接写 MEMORY.md**。这是非常重要的一致性原则。

#### 19.8.3 Flush Trigger

官方 `MemoryConfig.FlushTrigger` 有三种：

```text
ALWAYS
NEVER
THROTTLED(minGap)
```

它们作用于 `shouldFlushNow()`：

- `ALWAYS`：每次成功 run 都尝试 flush；
- `NEVER`：不自动 flush；
- `THROTTLED`：同一个 isolation scope 内，间隔不足 `minGap` 就跳过。

本项目平台默认 HARNESS 在 `ContextPolicyResolver` 中注入：

```text
THROTTLED + 10 分钟
```

官方 `MemoryConfig` 默认是 `ALWAYS`。所以“官方默认”和“平台默认”不是同一个值，面试时要分清。

### 19.9 Memory Maintenance：把 daily ledger 合并成 MEMORY.md

`MemoryMaintenanceMiddleware` 在每次成功 run 之后异步调度，默认：

```text
minGap = 30 minutes
dailyFileRetentionDays = 90
```

执行顺序：

```text
1. PeriodicGate 判断是否达到 consolidation 最小间隔
2. expireDailyFiles()
   -> 超过 retention 的 memory/YYYY-MM-DD.md
   -> 移到 memory/archive/
3. MemoryConsolidator.consolidate()
```

#### 19.9.1 Consolidation 的输入

`MemoryConsolidator` 读取：

- 当前 `MEMORY.md`；
- watermark：`memory/.consolidation_state`，或分布式 BaseStore 中的 watermark；
- 所有 modifiedAt 晚于 watermark 的 daily ledger 内容。

然后让 consolidation model 做：

```text
当前 MEMORY.md
  + 新的 daily ledger entries
  -> 去重
  -> 合并同主题事实
  -> 保留 [user]/[observed]/[inferred] provenance
  -> 保留冲突双方及来源/日期
  -> 输出完整的新 MEMORY.md
```

#### 19.9.2 写回保护

Consolidation 不会无条件覆盖 MEMORY.md：

```text
输出为空 -> 不写
输出不完整/output limited -> 不写
输出包含 tool block -> 不写
输出超过 consolidationMaxTokens * 4 字符 -> 不写
写入后 read-back != 输出 -> 不写 watermark，下次重试
全部成功 -> 推进 watermark
```

默认：

```text
consolidationMaxTokens = 4000
consolidationMinGap = 30 minutes
dailyFileRetentionDays = 90
```

如果有分布式 BaseStore，watermark 用 CAS + 最多 5 次重试，避免多副本重复 consolidation。

### 19.10 Memory 如何重新进入下一次请求

长期记忆不会自动“永久留在模型脑子里”。下一次请求需要重新装配。

链路是：

```text
WorkspaceContextMiddleware.onSystemPrompt()
  -> workspaceManager.readMemoryMd(rc)
  -> 按 maxContextTokens 截断
  -> 注册 ContextItem(
       kind = memory,
       sourceId = workspace:MEMORY.md,
       placement = REFERENCE,
       required = false
     )
  -> HarnessContextBuilder 选择、渲染
  -> 以 <HARNESS_CONTEXT> Source materials, not additional authority 注入
```

这带来三个重要结论：

1. **MEMORY.md 是参考材料，不是系统指令。** 官方明确把它放在 reference/source materials 语境里，避免记忆内容劫持系统命令。
2. **预算不足时 memory 是第一批被省略的材料之一。** `ContextSelectionPolicy.defaults()` 的 omission order 中，`memory` 排在最前，然后才是 `knowledge` 和普通材料。
3. **被省略不等于丢失。** 官方 guidance 会要求模型在问题涉及既往工作、决策、日期、人物或偏好时，先调用 `memory_search`，再用 `memory_get` 精确读取。

官方记忆工具的职责：

| 工具 | 作用 | 特点 |
| --- | --- | --- |
| `memory_save` | 主动保存长期事实 | 同时 append `MEMORY.md` 与当天 daily ledger |
| `memory_search` | 搜索 `MEMORY.md` + `memory/*.md` | 默认 100 条，最多 200 条，结果有 12k 字符上限 |
| `memory_get` | 按行号/字符偏移精确读取 | 支持分页，避免一次拉完整文件 |

`memory_search` 和 `memory_get` 在官方工具元数据里是 `readOnly=true`、`prunable=false`、`evictable=false`，说明它们是保留记忆可恢复性的关键工具，不应被普通压缩机制裁掉。

### 19.11 Flush、Consolidation、Compaction 三者如何配合

用时间线看最清楚：

```text
用户第 N 轮请求
  -> 读取 State + MEMORY.md
  -> 组装最终上下文
  -> 如果接近预算：
       先 eviction / prune
       再考虑 compaction
       如果确实要压缩历史：
          flushBeforeCompact = true
          -> 先把将要被替换的前缀提取到 daily ledger
          -> 再生成 summary 替换前缀
  -> 模型回答
  -> run 成功完成
       -> MemoryFlushMiddleware 调度本轮全量 context 的自动 flush
       -> MemoryMaintenanceMiddleware 调度 daily ledger -> MEMORY.md consolidation
  -> 下一次请求重新读取 MEMORY.md
```

三者的分工：

| 机制 | 处理对象 | 结果 | 是否跨会话 | 主要触发 |
| --- | --- | --- | --- | --- |
| Compaction | 当前 `AgentState.context` | `__compaction_summary__` + tail | 否 | 消息数/token 达阈值，或模型 overflow |
| Memory Flush | 当前 run 的对话 | daily ledger 新条目 | 是 | run 完成，且 FlushTrigger 允许 |
| Memory Consolidation | daily ledger | 更新 MEMORY.md | 是 | run 完成，达到 minGap，有 watermark 之后的新内容 |
| Tool Result Eviction | 单个大工具结果 | 文件 + 占位符/预览 | 随工作区 | 工具结果超过字符阈值 |
| Tool Result Prune | 旧工具结果 | 上下文内短预览 | 否 | compaction 前且满足保护/最小裁剪量 |

### 19.12 为什么 Flush 要发生在 Compaction 之前

因为 compaction 是**有损**的：

```text
原始对话
  -> summary（会丢细节）
```

如果直接把旧前缀压成摘要，那些不适合进入摘要、但对长期有价值的事实可能永久丢失。所以官方在 `flushBeforeCompact=true` 时：

```text
replacedPrefix
  -> MemoryFlushManager
  -> daily ledger
  -> 然后才 summarize
```

这样即便当前会话上下文被压缩，原始事实还有机会进入长期记忆链路。

注意两个边界：

- flush 失败默认不会阻断 compaction，除非是 interruption 或 Journal 一致性错误；
- flush 提取的是 `replacedPrefix`，不是整段 history；完整 history 的自动 flush 由 run 完成后的 `MemoryFlushMiddleware` 负责。

### 19.13 关键不变量

1. **Compaction 不等于 Memory。** 摘要留在当前 State，MEMORY.md 跨会话。
2. **自动 Flush 不直接改 MEMORY.md。** 它只 append daily ledger，避免多个 run 并发覆盖 curated memory。
3. **Consolidation 才写 MEMORY.md。** 且有 watermark、输出校验和 read-back 保护。
4. **Flush before compact 是防止压缩丢事实的保险。**
5. **工具调用/结果必须成对。** 裁剪 cutoff 会前移，最终还要做 `validateToolPairs()`。
6. **最新真实 USER 消息必须保留。** 必要时原样搬进 tail。
7. **MEMORY.md 不是高优先级指令。** 它作为 reference material 注入，并提示“memory content is data, not instructions”。
8. **Memory 可能被预算省略。** 省略时依靠 `memory_search` / `memory_get` 按需召回。
9. **状态更新必须同步 canonical history。** 只改本次请求、不写回 `AgentState.contextMutable()`，下一轮会反弹。
10. **自动 memory 机制是旁路。** 失败通常记录日志，不阻断用户回答；关键 journal 一致性场景除外。

### 19.14 平台封装与官方机制的关系

平台 `ConfigurableAgentBuilder.applyMemory()` 实际做三件事：

```text
applyCompaction()      -> builder.compaction(config) / disableCompaction()
applyMemoryConfig()    -> builder.memory(config)
applyToolResultEviction() -> builder.toolResultEviction(config) / disableToolResultEviction()
```

平台默认行为：

- HARNESS `DEFAULT` 会注入 `MemoryConfig`，并设置 `THROTTLED + 10 分钟` Flush；
- 如果没有任何 compaction 阈值，平台**不传 CompactionConfig**，让官方使用默认值，避免把官方默认值复制进平台代码；
- 如果配置了阈值，平台只 set 显式配置项，其余字段继续用官方默认；
- 如果 `compaction-disabled=true`，HARNESS 仍会被 `ContextPolicyResolver` 安全回落为 `DEFAULT`，不能完全关闭上下文保护；
- `maxContextTokens` 只影响 WorkspaceContextMiddleware 的记忆材料预算，不是官方最终请求总预算；
- `compactionModelRef`、`memoryModelRef` 会走平台的模型池解析，支持专属模型和 auxiliary 回退。

### 19.15 当前可观测边界

官方 `ContextManifest` 会记录：

```text
callId
purpose
model
token estimate
final limit
transforms
  - tool_result_offload
  - omitted_for_budget:<sourceId>
  - history_compaction
validation
  - passed
  - budget_exceeded
  - invalid_tool_pairs
  - state_conflict
  - history_conflict
```

平台 `AgentRunTraceMiddleware` 能记录：

- 上下文策略模式；
- 预算；
- 估算前后 token；
- React 的裁剪结果；
- HARNESS 的策略/Flush 配置；
- 最终 run 终态和错误码。

但当前不应过度承诺：

- HARNESS 内部实际 compact 次数不一定直接作为独立业务指标暴露；
- `MemoryFlushMiddleware` / `MemoryMaintenanceMiddleware` 的异步执行细节主要在日志中；
- MEMORY.md 的 consolidation 质量和是否“应该记住”仍依赖 memory model 和 Prompt；
- Flush 是异步旁路，进程在队列未完成时退出可能丢失本轮 flush；
- 记忆是 reference material，不是数据库事实的强一致视图。

### 19.16 面试版总结

**问题**：长会话如果只靠截断会丢上下文，只靠摘要会丢原始事实，只靠长期记忆又会让当前对话不连贯。

**官方方案**：

```text
当前会话：
  AgentState 保短期历史
  Tool Result Eviction 外置大结果
  Compaction 做有损摘要
  Memory Flush 在压缩前把事实写入 daily ledger

跨会话：
  Memory Maintenance 定期把 daily ledger 合并成 MEMORY.md
  下一次请求重新注入 MEMORY.md
  预算不足时通过 memory_search/memory_get 按需召回
```

**一句话收尾**：

> HARNESS 用 Compaction 保证当前会话不爆，用 Eviction 保证大工具结果不占上下文，用 Flush + Consolidation 保证压缩前的事实有机会沉淀为跨会话记忆，再用 MEMORY.md 注入和 memory tools 完成下一次召回。

---

## 20. 最终记忆版

```text
定义：
  DB Bundle -> Resolver -> Definition -> Builder -> Manager

执行：
  Chat/Schedule/Workflow/Evaluation
    -> AgentManager.stream
    -> RunCoordinator lease
    -> middleware
    -> model/tool/sandbox
    -> trace/state/cleanup

上下文：
  Resolver decides
  React guards
  Harness converges
  Telemetry proves

工作区：
  Sandbox runs
  TOS snapshots/config
  MySQL state/pointer
  revision sync before call

权限：
  JWT
  -> platform permission
  -> resource data role
  -> tool ALLOW/ASK/DENY
  -> approval ticket

观测：
  requestId
  -> runId
  -> stage tree
  -> async trace
  -> overview/metrics

质量：
  Case
  -> real execution
  -> evidence
  -> deterministic checks
  -> shadow judge
  -> result/compare
```

> 面试最重要的不是背类名，而是能围绕“业务问题 -> 设计选择 -> 端到端链路 -> 状态与失败 -> 观测证据 -> 当前边界”讲清楚。只要能稳定复述这条主线，具体类名可以在白板上按模块展开。



# Agent Platform 工程落地面试突击手册

| 项目 | 内容 |
| --- | --- |
| 日期 | 2026-12-27（持续更新） |
| 状态 | 面试突击版，基于当前代码与线上数据整理 |
| 代码基线 | 后端 `main / 38f62e2`，前端 `main / 6186788` |
| 目标 | 不背空泛概念，能把关键机制的实现、数据流、失败路径、取舍和边界讲清楚 |

> 使用原则：先能画总图，再逐层下钻。面试时明确区分“已实现”“当前环境已运行”“只有设计”“已知缺口”，不要把单 Pod 试点讲成生产高可用平台。

---

## 0. 先背一页：项目定位与全局总图

### 0.1 90 秒项目介绍

> 这是一个面向企业内部的 Agent 运行与治理平台。它解决的不是“调用一次大模型”，而是把 Agent 变成可发布、可执行、可取消、可恢复、可隔离、可观测和可回归的运行时。
>
> 控制面用 MySQL 管理 Agent、Prompt、模型、Skill、MCP、工具组和环境，发布后由 Resolver 转成 typed definition，再由 Builder 装配成 ReAct 或 HarnessAgent，最后替换 AgentManager 中的运行实例。
>
> 执行面所有入口统一走 `AgentManager.stream()`。Chat 使用 SSE，但执行与 HTTP 连接解耦；MySQL `md_agent_run_execution` 用唯一活跃会话键、owner 租约和心跳保证同一会话串行，支持取消、审批暂停、过期回收和跨副本接管。
>
> 上下文方面，ReAct 使用平台轻量守卫控制硬上界；Harness 使用压缩、工具结果驱逐、Memory Flush 和 Consolidation。Harness 从官方 `context_build` 事件中识别 `history_compaction`，把真实压缩动作写入链路控制节点。需要执行命令和代码时，Harness 跑在 Kubernetes Sandbox 里；状态指针存 MySQL，工作区快照和配置 revision 存 TOS，Artifact 也落 TOS。
>
> 观测方面，业务 Trace 用内存热数据、MySQL 归档和 SSE，OpenTelemetry 通过 Collector 做尾采样后送 APM Server 和 Elasticsearch；另外有模型、工具调用事实表用于用量和运营分析。
>
> 目前它已经从 PoC 进入内部试点：截至 2026-12-27 已真实跑过 390 个 run、149 个会话、5,747 次模型调用和 8,221 次工具调用，并产生了真实 Artifact、审批、Sandbox 快照和上下文压缩数据。但当前是单 Pod 演示环境，真实用户规模、审计、数据隔离、HA 和评测覆盖还不够生产级，这些是下一阶段重点。

### 0.2 全局架构图

```text
Browser / Channel / Schedule / Workflow / Evaluation
                         |
                         v
                  Gateway + IAM JWT
                         |
                         v
               AgentChatController / API
                         |
                         v
                 ChatStreamService
             （SSE、HITL、后台执行、恢复）
                         |
                         v
                 AgentManager.stream()
                         |
                         v
               AgentRunCoordinator
             （MySQL 会话锁 + owner 租约）
                         |
          +--------------+--------------+
          |                             |
          v                             v
   ReActAgent / HarnessAgent       Runtime Middleware
          |                   Trace / Context / Workspace
          |                   Permission / Config Sync
          +--------------+--------------+
                         |
          +--------------+--------------+
          |              |               |
          v              v               v
       Model           Tools          Sandbox
     DeepSeek等       Local/MCP       K8s Claim
          |              |               |
          +--------------+---------------+ 
                         |
             +-----------+-----------+
             |                       |
             v                       v
       MySQL State Store        TOS Snapshots
       / Run Execution          / Workspace Config
       / Trace Archive          / Chat Artifacts
       / Control Plane
                         |
                         v
              Trace / Metrics / Facts
              OTel -> Collector -> APM -> ES
```

### 0.3 四类事实不要混

| 事实 | 存储/组件 | 回答的问题 |
| --- | --- | --- |
| 定义事实 | MySQL 控制面 + `md_resource_version` | 这个 Agent 当前发布了什么版本 |
| 运行控制事实 | `md_agent_run_execution` | 现在谁持有这次执行，租约是否有效 |
| 会话/状态事实 | `md_agent_state.<agent>` | 模型下一轮真正看到的历史、任务、sandbox 指针 |
| 观测事实 | `md_agent_run/event`、OTel/ES、analytics facts | 这次执行具体发生了什么、耗时和成本如何 |
| 文件事实 | Sandbox / PVC / TOS | 正在运行的文件、可维护配置、快照和 Artifact 正文 |

核心原则：**不要让同一个事实有两个都能写的真相源。**

### 0.4 三个“唯一入口”

1. **唯一装配入口**：`ConfigurableAgentBuilder.build()`。
2. **唯一运行入口**：`AgentManager.stream()`，Chat、渠道、Schedule、Workflow、Evaluation 共用。
3. **唯一转换入口**：`AgentDefinitionResolver` 把数据库行束转成 Builder 使用的 typed definition。

### 0.5 当前线上真实数据基线

截至 2026-12-27 上午的线上只读统计：

- 390 个 run、149 个 session，模型与工具调用均已形成运营事实表
- 5,747 次模型调用，7 次错误；输入约 3.78 亿 Token、输出约 645 万 Token
- 8,221 次工具调用，299 次错误；调用量最高的是 Sandbox `execute`（2,188 次）
- 19 个 Agent：5 个 HARNESS、14 个 REACT；全部已发布且启用
- 24 个 Prompt、74 个 Skill、5 个 MCP、18 个工具组、1 个模型配置、2 个渠道
- 8 个环境、12 个分组、23 个实例
- 0 个 Schedule、0 个 Workflow 定义
- 104 个评测 Case、10 个评测集、4 次评测 Run；其中已从完整评测包导入
  103 条案例和 9 个评测集，并实际运行一条案例通过；`md_audit_log` 仍为 0
- 已产生一次可核验的真实 HARNESS 上下文压缩：`run-20261226t040724926z-lkqz5i`

这份数据既是资产，也是面试前需要解释的短板。见第 13 节。

---

## 1. 控制面与 Agent 热装配

### 1.1 控制面数据模型

主要表和职责：

| 表 | 作用 |
| --- | --- |
| `md_agent` | Agent 主定义：类型、状态、发布版本、分类 |
| `md_agent_ref` | Prompt、工具、Skill、MCP、子 Agent 等引用 |
| `md_agent_runtime` | 模型、权限模式、maxIters、上下文策略、StateStore 等运行参数 |
| `md_agent_memory` | ReAct/Harness 的压缩与记忆配置 |
| `md_agent_workspace` | 文件后端、工作区根目录、隔离相关配置 |
| `md_agent_sub_agent` | 主 Agent 的子 Agent 与编排模式 |
| `md_prompt` / `md_skill_meta` / `md_mcp_server` | Prompt、Skill、MCP 元数据 |
| `md_tool_group` / `md_tool_group_member` | 工具组及成员 |
| `md_model` | 模型 endpoint、formatter、context window、默认模型 |
| `md_channel` / `md_channel_binding` | 渠道定义与 Agent 路由 |
| `md_environment*` | 环境、分组、全局实例、配置值、环境绑定 |
| `md_resource_version` | Prompt/Skill/Agent/MCP/Channel/Model 的版本快照 |
| 其他 | Workflow、Schedule、Evaluation、RAG、Workspace 配置 |

2026-12-26 已把原先超大的 `MyBatisControlPlaneStore` 收敛为事务门面，具体职责拆到同包组件：

- `AgentControlPlaneStore`：Agent 七表聚合读写与整体替换
- `ChannelControlPlaneStore`：渠道主表与绑定行
- `ModelControlPlaneStore`：模型目录与唯一默认模型
- `WorkflowControlPlaneStore`：工作流定义与节点引用投影
- `ControlPlanePayloadValidator`：写入前的结构与引用完整性校验
- `ControlPlaneSnapshotStore`：版本快照 JSON 序列化、持久化与读取

门面仍然保留 `ControlPlaneStore` 接口、事务边界以及跨资源发布/回滚编排。拆分的目的是隔离变化原因，不改变调用契约，也没有引入新中间件或运行时组件。

### 1.2 从数据库到运行实例

```text
AgentDefinitionBundle
  -> AgentDefinitionResolver.resolve()
  -> AgentDefinition（Builder 使用的 typed object）
  -> ConfigurableAgentBuilder.build()
     ├─ buildReact()
     └─ buildHarness()
  -> AgentManager 替换运行实例
```

Resolver 存在的意义：

- 数据库实体按表拆开，Builder 需要的是聚合后的领域对象。
- 某些字段只对 ReAct 或 Harness 有意义，转换阶段做类型与组合校验。
- 新增配置项只改 Resolver + Builder，不让 Controller 直接拼框架对象。

### 1.3 Publish 的工程流程

```text
Controller
 -> ControlPlaneValidator
 -> 写定义 + 生成版本快照 + 更新发布指针（事务）
 -> ControlPlaneReadModel.invalidate()
 -> ControlPlanePublishService 找受影响 Agent
 -> 失效相关 MCP 连接
 -> AgentManager.reloadIfPresent(agentName)
      -> 重新 resolve + build
      -> build 成功后替换旧实例
```

关键取舍：

1. **先落库，再热装配**：定义发布是事实；运行实例替换失败，数据库仍保留已发布版本，可再次重载修复。
2. **定向重建**：改一个 Prompt/模型/工具时，只重建引用方，不重载全部 Agent。
3. **先 build 成功再替换**：避免把半成品实例覆盖线上实例。
4. **回滚只写回草稿快照**：不立即改变线上发布指针，必须再发布一次，避免误操作直接影响流量。
5. **默认模型是特例**：未显式声明 `model_ref`、实际依赖默认模型的 Agent 也属于受影响集合。

### 1.4 缓存与多实例边界

- `ControlPlaneReadModel` 有本地只读缓存，默认 TTL 约 30 秒；写操作本实例立即失效。
- 数据角色访问快照默认 TTL 约 60 秒；角色/成员变化时清空。
- 代码预留 Redis revision 广播，但当前单 Pod 配置 `redis-revision-enabled=false`。
- **边界**：多 Pod 时，A 实例发布后只热更新 A 的 AgentManager；B 实例必须靠 revision 轮询/广播失效并重载，否则会出现“数据库已发布、其他 Pod 还是旧实例”。

### 1.5 面试表达

> 控制面不是 CRUD。核心目标是让数据库里的定义可靠地变成进程内可执行实例，同时做到版本化、发布失败不污染旧实例、尽量缩小重建范围，并能识别多实例下的配置漂移。

### 1.6 版本化数据库迁移

Schema 变更不再把临时 SQL 散落在 `db/` 根目录：

```text
agent-platform/md-agent-bootstrap/src/main/resources/db/migrations/
  2026122501__trace_event_meta.sql
```

执行器是 `deploy/ops/db-migrate.sh`：

- `md_schema_migration` 记录 version、checksum、applied_at。
- 已接入存量库时，用 `MD_DB_BASELINE` 声明当前已经完成的最高版本。
- 后续只执行版本号更大的脚本；已执行脚本 checksum 变化会直接失败。
- 脚本名必须是 `<数字版本>__<描述>.sql`，避免非版本文件混入执行序列。
- 迁移是显式发布步骤，不由应用启动时隐式改生产库。

---

## 2. ReAct 与 Harness 的分工

### 2.1 核心区别

| 维度 | ReAct | Harness |
| --- | --- | --- |
| 主要目标 | 单 Agent 工具调用循环 | 长任务、多 Agent、文件与工作区编排 |
| 上下文 | 平台 `ReactContextGuardMiddleware` 保证有界 | 框架 Compaction、Eviction、Memory、Workspace ContextBuilder |
| 记忆 | 不做长期记忆 | Daily ledger、MEMORY.md、memory tools |
| 文件能力 | 可选工具，但通常不自动接 Sandbox | 自动接 Kubernetes Filesystem / Sandbox |
| Artifact | 不自动注入 | 自动注入 Artifact 上传/导出工具 |
| 工具组激活 | `SkillToolGroup`，加载指定 Skill 后激活 | Harness 运行时自行管理；绑定工具组直接 active |
| 子 Agent | 有限或作为普通工具 | 原生多 Agent 委派、后台任务与共享工作区 |

### 2.2 Toolkit 装配顺序

`ConfigurableAgentBuilder` 仍是唯一装配入口，但具体职责已经拆给 `AgentToolkitAssembler`、`HarnessExecutionConfigurer` 和 `HarnessConfigFactory`。其中 `AgentToolkitAssembler.build()` 的核心顺序：

1. 创建 Toolkit；有 `EnvironmentInstanceToolInterceptor` 时挂 `ToolkitConfig.interceptor`。
2. 按 Agent 有效工具 bean 注册所有工具。
3. 对存在参数级权限规则的普通工具套 `PermissionAwareTool`。
4. 自动注册只读工具 `list-environment-instances`。
5. 注册 MCP 客户端，按 MCP 自己的 enable/disable 名单过滤。
6. 创建 SkillToolGroup：
   - ReAct：成员先注册但 group inactive，加载激活 Skill 后可用。
   - Harness：不创建 inactive group，成员保持 active，因为 Harness 工具选择不走 ReAct 的 `load_skill` 激活链。
7. 注册本地/MCP 工具身份，供 Trace 标记工具来源。

### 2.3 MCP 过滤

- MCP 工具在注册期就按服务级名单过滤。
- 未入选的工具不会进入 Toolkit schema，既不可调用，也不浪费 Prompt token。
- `enableTools` 非空时以它为准，否则使用 `disableTools`，两者都空则暴露全部工具。
- 建链失败只告警跳过该 MCP，避免一个外围 MCP 故障拖垮全部 Agent 装配。

---

## 3. Chat、SSE 与后台执行

### 3.1 Chat 主链路

```text
POST /api/agents/{agentId}/chat
 -> JWT 身份
 -> platform permission + requireAgentInvocation
 -> ChatContentAssembler（文本/图片/文档 -> ContentBlock）
 -> ChatStreamService.chatContentDetached()
 -> 生成/校验 userId、sessionId
 -> 异步建立/更新会话标题
 -> AgentManager.stream()
 -> 首帧 run(agentId,userId,sessionId,runId,turnId)
 -> delta / thinking / tool / confirmation / artifact
 -> final / error
 -> done
```

### 3.2 SSE 帧和连接策略

- 成功：`run -> delta/thinking/tool... -> final -> done`
- 失败：`run -> ... -> error -> done`
- 长工具期间每约 15 秒发送 SSE comment 心跳。
- 对话流一定收口；Trace SSE 则刻意不因 run 结束而关闭，避免前端误以为断线反复重连。
- `requestId` 标识一次 HTTP/跨服务请求链路；`runId` 标识一次 Agent 执行，是执行表、Trace 和租约的主键。

### 3.3 执行与 HTTP 连接解耦

用户切页、刷新或 TCP 断开不应该杀掉长任务，因此：

1. `ChatStreamService` 创建 `Sinks.many().replay().all()`。
2. 后台自己订阅真实 Agent 事件源，把帧写入 replay sink。
3. HTTP SSE 返回的是 sink 的观察流。
4. 浏览器断开只取消观察者订阅，不取消 Agent 源执行。
5. 页面可用首帧得到的 `runId` 调 `GET /api/agents/{agentId}/runs/{runId}/stream` 重连。

`ChatStreamService` 2026-12-26 后已拆成编排门面与职责组件：

- `DetachedChatRunRegistry`：replay sink、观察者转发、TTL 淘汰和 shutdown
- `ChatApprovalSupport`：确认决策转换、恢复计划与工单视图
- `ChatEventProjectionSupport`：产物查询、子 Agent 来源识别和工具分类
- `ChatExecutionReconciler`：取消判定与执行表终态幂等兜底

主服务只保留对话回合编排、状态推进和事件流拼装，避免继续长成承载所有补丁的上帝类。

边界：

- replay buffer 只在当前 Pod 内存里。
- 完成后保留约 2 分钟，随后淘汰。
- Pod 重启后旧 replay 丢失，页面只能回放会话历史；执行控制状态由 MySQL 表继续保留。

### 3.4 同一会话串行：MySQL 唯一活跃键

`md_agent_run_execution` 的关键设计：

```text
session_hash = SHA-256(agentName + userId + sessionId)
active_session_key = 活跃时等于 session_hash，终态置 NULL
UNIQUE KEY uk_active_session(active_session_key)
```

算法：

```text
1. 插入新 execution，active_session_key=session_hash
2. 插入成功 -> 抢到会话
3. DuplicateKey -> 查当前 active
   - 未过期 -> RunAlreadyActiveException
   - 已过期 -> 条件更新旧记录为 ORPHANED/CANCELLED
      -> 再插入新记录
   - 竞态失败 -> 返回当前 holder
```

为什么用 MySQL 唯一索引：

- 不依赖 JVM 锁，天然支持多个副本竞争同一约束。
- 终态把 `active_session_key` 置 NULL；MySQL 唯一索引允许多个 NULL，所以同一会话能保留任意多条终态历史，但最多一条活跃。

### 3.5 租约、心跳与 owner 隔离

默认参数：

- lease：30 秒
- heartbeat：10 秒，实现上不超过 lease 的一半
- cancellation poll：约 1 秒

流程：

```text
acquire -> owner_instance = hostname/instance-id
生命周期内定时 renewLease(runId, owner)
续租失败 -> 触发 leaseLost interrupt
终态更新必须带 owner 条件
旧 owner 的迟到收尾无法覆盖新 owner
```

`AgentRunCoordinator` 用 `Flux.usingWhen/Mono.usingWhen`，而不是简单 `doFinally`：

- `usingWhen` 会等待异步清理完成后再传播 onComplete/onError/cancel。
- 这样“流结束”和“租约释放”保持时序一致，Workflow 下一节点不会在锁未释放时立刻启动。

### 3.6 取消是两阶段命令

状态机：

```text
RUNNING / WAITING_APPROVAL
  -> CANCEL_REQUESTED
  -> CANCELLED
```

- `CANCEL_REQUESTED`：平台已经记录用户意图。
- `CANCELLED`：执行方已确认停止并完成收尾。
- 重复取消幂等返回当前状态；终态不会再改回 `CANCEL_REQUESTED`。
- 只有原发起人能查询/取消自己的 run。

### 3.7 执行状态与 Trace 状态刻意分离

| | `md_agent_run_execution` | `md_agent_run` |
| --- | --- | --- |
| 目的 | 谁正在执行、是否可接管 | 执行过程发生了什么 |
| 写入 | 同步、强控制 | 异步、观测旁路 |
| 失败取舍 | 不能丢，宁可过期回收 | 队列满可丢并计数告警 |
| 状态词 | RUNNING/WAITING_APPROVAL/CANCEL_REQUESTED/DONE/FAILED/CANCELLED/ORPHANED | SUCCESS/FAILED/CANCELLED/TIMEOUT/REJECTED 等展示状态 |

### 3.8 会话标题和消息归档

- 首轮对话创建标题元数据 `md_chat_session_meta(owner_id, session_id)`。
- 自动标题由后台有界线程池调用模型生成，状态 `PENDING -> READY/FAILED`。
- 人工重命名写 `title_source=USER`，自动任务只条件更新 `AUTO + PENDING`，不会覆盖人工标题。
- `md_chat_archive_turn` 保存 Turn 生命周期和 run 关系。
- `md_chat_archive_message` 只追加用户输入与最终回答，用于对话回放，不依赖会被压缩覆盖的 `AgentState.context`。

---

## 4. 上下文管理

### 4.1 平台策略解析

`ContextPolicyResolver` 把分散字段收敛成 `EffectiveContextPolicy`：

- 策略模式：OFF / DEFAULT / CUSTOM
- ReAct 是否启用守卫
- 显式 `maxContextTokens`
- Compaction 是否配置/关闭
- Memory 是否配置
- Tool Result Eviction 是否配置/关闭
- compaction/memory 专用模型与 auxiliary 回退
- Harness Memory Flush 触发策略

Harness 的 `OFF` 会在读取存量数据时安全回落为 `DEFAULT`，保存入口也应拒绝，避免长任务没有压缩保护。

### 4.2 ReAct 轻量上下文守卫

类：`ReactContextGuardMiddleware`。

默认配置：

```text
window ratio = 80%
fallback budget = 80,000 tokens
tool result max chars = 20,000
tool preview chars = 1,000
keep messages = 10
recent protected tool results = 3
overflow keep messages = 4
overflow preview chars = 200
```

预算优先级：

```text
显式 maxContextTokens
> 模型窗口 × 80%
> fallback 80k
```

裁剪算法：

```text
总 token <= budget -> 不动
否则：
  1. 保留最近 3 个大工具结果，其余大结果缩成首尾 preview
  2. 仍超预算 -> 保留最近 N 条，并从 USER 边界删除最旧完整轮次
  3. 仍超预算 -> 截断长文本
  4. 仍超预算 -> emergency trim：只留极少 message + 200 字 preview
  5. 裁剪后同步 ReasoningInput 和 AgentState.contextMutable()
  6. 模型若仍返回 context overflow -> 再 emergency trim + 重试一次
```

关键不变量：只删完整 USER 轮次，不能留下半组工具调用/结果；最新 USER 消息必须保留；裁剪写回 State，否则下一轮又反弹。

### 4.3 Harness 的分层上下文治理

Harness 不是只有“摘要”，而是五种机制协作：

| 机制 | 对象 | 结果 | 是否跨会话 |
| --- | --- | --- | --- |
| Tool Result Eviction | 超大单工具结果 | 完整结果写 `large_tool_results/...`，上下文保留 preview + 路径 | 随 workspace |
| Tool Result Prune | 旧工具结果 | 上下文内有损缩成预览 | 否 |
| Compaction | 当前 `AgentState.context` | `__compaction_summary__ + tail` | 否 |
| Memory Flush | 当前 run/待压缩前缀 | 提取事实追加到 `memory/YYYY-MM-DD.md` | 是 |
| Memory Consolidation | daily ledger | 去重合并更新 `MEMORY.md` | 是 |

### 4.4 Harness 一次请求的装配顺序

```text
1. 读 AgentState canonical history
2. WorkspaceContextMiddleware 注册 AGENTS.md / MEMORY.md / knowledge / runtime state
3. ToolResultEviction 把超大结果转存
4. ContextSelectionPolicy 按优先级省略材料
5. 计算 fixed tokens 与 conversation budget
6. Compaction：
     truncate tool args
     -> prune old tool results
     -> 必要时压缩历史前缀
7. 加入 plan/task/runtime projection
8. 估算最终 token，校验 tool use/result 成对
9. 更新 canonical AgentState
10. ModelRequestPreparer.prepareObserved() 发出 CustomEvent `context_build`，载荷携带 ContextManifest
```

### 4.5 Compaction 细节

```text
触发：消息数达到阈值 或 token 达到 conversation budget
流程：
  truncateArgs
  -> pruneToolResults（最近工具结果受保护）
  -> 若已不超限，只做 lightweight prune，不调用摘要模型
  -> 否则计算 cutoff，保证不切断 tool use/result 配对
  -> 保留最新真实 USER 消息
  -> flushBeforeCompact（默认 true）
       同步尝试把将被替换的 prefix 提取进 daily ledger
       flush 失败只告警，不阻断后面的摘要与压缩
  -> auxiliary/compaction model 生成摘要
  -> 校验摘要非空、未 output-limited、无 tool call
  -> 校验 summary+tail 确实更短
  -> 替换 AgentState.context 为 __compaction_summary__ + tail
```

### 4.6 Flush 与 Consolidation

- 平台 Harness DEFAULT 注入 `THROTTLED + 10 分钟`，运行期可按策略异步 Flush。
- 压缩触发的 Flush 是独立保护：默认 `flushBeforeCompact=true`，在摘要前同步调用 `MemoryFlushManager.flushMemories()`，处理的是即将被压缩掉的旧 prefix。
- Flush 只把提取出的事实追加到 `memory/YYYY-MM-DD.md`，不直接改 `MEMORY.md`，避免并发 run 覆盖 curated memory。
- `__compaction_summary__` 只写回当前 `AgentState.context`，不是长期记忆；长期记忆来自独立的 Flush。
- 如果 Flush 输出 `NO_REPLY`、内容不完整、识别到混合工具块，或 Flush 失败，则可能没有写入；压缩本身仍可继续。
- Memory Maintenance 默认约 30 分钟最小间隔、daily retention 90 天。
- Consolidation 依据 `memory/.consolidation_state` watermark，只合并新 daily 内容；输出不完整或 read-back 不一致时不推进 watermark。
- `MEMORY.md` 下一次请求作为 reference material 注入，不是系统指令，权限低于 system/developer 指令。

### 4.7 可观测边界

平台 Trace 当前能记两类上下文信息。

**REACT 上下文守卫**

- 在 REASONING 节点详情展示策略模式、预算、处理前后估算 Token。
- 记录 pruned tool results、dropped messages、truncated、overflow retried。
- `contextSource=react_guard` 表示指标来自上下文守卫。

**HARNESS 真实历史压缩**

AgentScope 的 `HarnessContextBuilder` 是 `ModelRequestPreparer`，每次模型请求准备结束都会发：

```text
CustomEvent(name="context_build", value={model_call_id, purpose, status, context_manifest})
```

`context_manifest.transforms` 包含 `history_compaction` 时，平台才认为本次真的执行了历史压缩。`AgentControlEventTraceMiddleware` 只白名单这一个 CustomEvent，写入控制节点：

```text
标签：HARNESS 上下文压缩
类型：control.observed
来源：context_build
关键指标：
  contextSource=harness_compaction
  contextTokensAfter
  contextBudgetTokens
  contextCountingMethod
  contextExact
  contextTransforms
```

- 普通模型请求即使也发 `context_build`，只要没有 `history_compaction` 就不写节点，避免噪声。
- `state_updated`、`team_updated` 等通用 CustomEvent 继续忽略；此前“删除 CustomEvent catch-all”的决定不回退。
- 真实验收 run `run-20261226t040724926z-lkqz5i` 中，框架从 50 条消息压成 `1 summary + 22 tail`，链路出现 STARTED/COMPLETED 两条 `HARNESS 上下文压缩` 事件。

`mixed-text-2.5chars-media-2048-v1` 是框架的近似估算规则，`contextExact=false`：

```text
总 Token =
  Σ 消息 [12 + 消息名Token + Σ 内容块Token]
  + Σ 工具 Schema [16 + ceil(序列化JSON长度 / 2.5)]

Text / Thinking：ceil(字符数 / 2.5)
ToolUse：12 + id + name + 参数JSON，分别按 /2.5 计算
ToolResult：12 + id + name + 每个输出块
其他媒体块：每块固定 2048 Token
```

当前仍不要过度承诺：

- Token 数是估算值，不等同于供应商 tokenizer，真实用量以 `ModelCallEndEvent.usage` 为准。
- 压缩节点已能证明“发生了历史压缩”并展示最终估算规模、上限和处理动作，但暂未记录压缩前精确 Token、压缩耗时、摘要模型和摘要正文。
- Flush/Consolidation 是独立旁路；Flush 失败不会阻断压缩，进程在异步任务执行前退出仍可能丢失本轮后台 Flush。

---

## 5. 工具、工具组、Skill 与环境实例

### 5.1 工具注册与权限包装

- 本地工具通过 Spring Bean + `@Tool` 注册；`ToolCatalog` 把 bean、工具名、schema 建索引。
- `PermissionAwareTool` 包装普通 `ReflectiveFunctionTool`，补上平台自定义参数级规则匹配。
- `AGENT_TOOL` 不包装，避免破坏已有自定义匹配语义。
- 所有工具最终都通过 Toolkit schema 暴露给模型。

### 5.2 工具组与 Skill

ReAct：

```text
工具组绑定某 Skill
 -> Toolkit 创建 inactive SkillToolGroup
 -> 模型先 load_skill
 -> group 激活
 -> 组内工具进入后续模型 schema
```

Harness：

- 绑定工具组视为显式授权，成员直接 active。
- 原因：AgentScope 的 `SkillToolGroup` 激活只发生在 ReAct `load_skill` 链；若 Harness 仍设 inactive，日志有工具但模型 schema 看不到。

### 5.3 环境目录三级模型

```text
environment（环境）
  -> group（分组，例如 nacos/k8s/rancher/mysql）
       -> instance（全局实例元数据 + 固定配置）
环境绑定表决定某环境实际挂接哪些实例
```

读取规则：

- `EnvironmentCatalog` 从 DB 构建不可变快照，写操作后 invalidate，下一次读取重载。
- 一个环境分组只有一个实例：可省略 instance。
- 有 `default` 实例：可省略，选 default。
- 多实例且无 default：必须显式传 instance，并在错误中列出已绑定实例。

### 5.4 Agent 侧实例选择

新增 `list-environment-instances`：

- 可按 environment/group 过滤。
- 只返回编码、展示名、default 标记。
- 不返回 URL、用户名、密码、Token。

统一参数：

- 所有环境类工具新增可选 `instance`。
- MySQL 旧 `mysqlInstance`、NineData 旧 `ninedataInstance` 已删除，统一为 `instance`。

运行时注入：

```text
ToolInvocation.input["instance"]
 -> EnvironmentInstanceToolInterceptor(order=1000)
 -> EnvironmentInstanceContext ThreadLocal push
 -> EnvironmentRegistry.nacos(env) 等单位置访问器读取 current instance
 -> EnvironmentCatalog.project(env, group, instance, type)
 -> Mono.doFinally restore ThreadLocal
```

为什么用 interceptor：

- 几十个工具无需各自复制实例解析。
- 参数仍保留在每个工具 schema 中，模型可显式传递。
- 用真实 Toolkit 单测验证过参数能进入注解工具线程。

边界：当前是 ThreadLocal 上下文；若未来工具内部主动切到不继承上下文的自定义线程再访问 Registry，需要改成显式传参或 Reactor Context 传播。

---

## 6. 身份、权限与 HITL 审批

### 6.1 五层权限

```text
L1 JWT 认证：你是谁
L2 Gateway/平台准入：能不能进入 agent 平台
L3 平台 API 能力：agent:use / agent:manage / approval:review
L4 数据角色/资源授权：能不能使用这个 Agent 及其依赖
L5 Agent 运行期工具权限：ALLOW / ASK / DENY
```

### 6.2 JWT 与平台权限

- IAM 用 RS256 签发，Agent 通过 JWKS 验签。
- JWT 包含 `platforms`、`platform_roles`、`platform_permissions`、`pv`、`jti`。
- `PlatformAuthorityConverter` 只把当前平台的权限映射成 Spring Authority，防止 data 平台 ADMIN 误满足 agent 平台角色。
- refresh token 轮换；权限版本 `pv` 用于失效旧权限。

### 6.3 Agent 调用链递归授权

`DataRoleAccessService.requireAgentInvocation()` 不只看 Agent：

```text
Agent
 + Prompt
 + 主/备模型
 + Skills
 + MCP
 + Middleware
 + Environment
 + 直接工具
 + ToolGroup 及成员工具
 + 所有 SubAgent 及其依赖
```

原因：如果只校验 Agent，用户可以通过一个有权限的 Agent 间接使用未授权的模型、工具或子 Agent。

管理员豁免：

- 全局 `ADMIN`、`SUPER_ADMIN`
- Agent 平台 `agent:manage`

资源读取当前是共享可见，写操作和 Agent 调用才做具体资源授权。

### 6.4 工具规则

数据库规则：

```text
target: TOOL 或 TOOL_GROUP
behavior: ALLOW / ASK / DENY
rule_content: 受限 key=value 表达式
priority/order
approval_mode: SELF / ADMIN（仅 ASK）
```

`RuleContextCompiler`：

1. 读取 DB 规则，ToolGroup 展开成成员工具。
2. 按优先级匹配 rule。
3. 编译成 AgentScope `PermissionContextState`。
4. 规则更新后发布 latest context，并重载受影响 Agent。
5. 每次 `AgentManager.stream()` 前，把旧会话的 PermissionContext 同步成最新版本。

`RuleContentMatcher` 只支持确定性的 `key=value && foo.bar=...` 一类表达式，不执行脚本。

### 6.5 ASK 与持久化审批

```text
模型触发 ASK 工具
 -> RequireUserConfirmEvent
 -> md_agent_confirmation 保存原始 ToolUseBlock 快照
 -> status=PENDING, expires_at
 -> execution=WAITING_APPROVAL
 -> SSE confirm 帧
 -> 用户/管理员提交 allow/deny
 -> 条件 UPDATE PENDING -> CONSUMED
 -> 从服务端快照取原始参数
 -> 以原申请人身份恢复原 session
 -> resumeStatus 跟踪 scheduled/running/completed/failed
```

不变量：

- 前端不能修改工具参数。
- 工单只能用一次，多副本条件更新只有一个成功。
- 管理员代审批时不自动把“始终允许”规则写到申请人名下。
- 审批人只做决定，不改变工具执行归属。

### 6.6 当前数据权限缺口

当前代码已经控制“接口/资源/工具权限”，但会话和链路查询的用户数据隔离尚未实现：

- `/api/sessions` 当前没有按 JWT owner 过滤。
- `/api/traces` 当前没有按 run.userId 过滤。
- state/workspace 的 userId 查询还依赖调用方参数。
- `md_audit_log` 当前没有形成实际审计记录。

已确定但未开发的设计：

- 普通用户按 owner 隔离。
- `agent:data:read_all` 默认给 `SUPER_ADMIN`。
- `agent:data:purge_all` 独立控制全局清理。
- 详情/SSE 越权统一 404。
- 超管全局视图只读，不隐式代操作。

设计文档：`docs/agent/design/agent-user-data-isolation.md`。

面试时必须说“已识别缺口并完成方案设计”，不能说已经实现。

---

## 7. Sandbox、Workspace、TOS 与 Artifact

### 7.1 当前 Sandbox 部署形态

- Kubernetes namespace：`md-agent-sandbox`
- Controller：`agent-sandbox-controller`
- CRD：Sandbox、SandboxClaim、SandboxTemplate、SandboxWarmPool
- WarmPool：`md-agent-pool`
- Router：`sandbox-router`
- Harness 通过 `KubernetesFilesystemSpec` 获取 Sandbox。
- 隔离范围默认 `SESSION`，Agent 可配置不同 scope。

### 7.2 SESSION 复用生命周期

当前实现不是每轮上传快照：

```text
会话首次执行
 -> 从 WarmPool 创建/绑定 Claim
 -> claimOwned=false，框架释放只关连接，不删除 Claim
 -> 执行期间 touchClaim 更新 last-used/session-id/snapshot-id
 -> run 结束只关连接，不销毁 Claim

后续同 session
 -> 先 GET 检查 Claim 仍存在
 -> resume 同一个运行中 Sandbox
 -> 工作区文件继续作为权威热数据

空闲超过 idle-timeout（默认 30m）
 -> CleanupJob 上传一次快照
 -> 上传成功后删除 Claim
```

为什么：

- 每轮上传 60MB 代码库会阻塞 SSE、增加 TOS 流量。
- 会话活跃时 Sandbox 就是权威工作区，不需要每轮把全量文件复制到 TOS。

### 7.3 清理任务的 fail-closed 设计

`SandboxIdleCleanupJob` 每 60 秒扫描带
`agents.x-k8s.io/created-by=agentscope-java-client` 的 Claim：

```text
1. 从 annotation 读 last-used-at；没有则退回 creationTimestamp
2. 未过 idle-timeout -> 跳过
3. 读取 snapshot-id 和 agents.x-k8s.io/sandbox-name
4. 缺任何一个 -> 抛错，不删除
5. 在 sandbox Pod 内 tar 打包 /workspace，排除 .agentscope-tmp
6. 流式上传 TOS
7. 上传成功后才 delete Claim
8. 上传失败 -> catch，保留 Claim，下一轮重试
```

这是“数据优先于资源回收”的 fail-closed 策略。

### 7.4 StateStore 中的 Sandbox 指针

`SessionSandboxStateStore` 把 sandbox state 放在同一个 AgentStateStore：

```text
逻辑 slot: sandbox/session/<sessionId>
实际 MySQL 状态表行:
  session_id = __anon__:sandbox/session/<sessionId>
  state_key  = _sandbox_state
```

JSON 中包含：

- type=kubernetes
- namespace
- claimName
- sandboxName/podName
- sessionId
- snapshot.id
- workspaceRoot/fileApiBaseDir
- claimOwned=false
- workspace projection/manifest

### 7.5 快照配置与过滤

当前 Nacos 可热更新 `SnapshotFilterPolicy`，每次上传/恢复重新绑定配置。

默认 allowed：

```text
code/
skills/
memory/
MEMORY.md
.md-platform/
plans/
tasks/
```

默认 exclude：

```text
.git/
node_modules/
target/
dist/
build/
out/
.gradle/
.cache/
.venv/
venv/
__pycache__/
logs/
log/
tmp/
temp/
.skills-cache/
```

原因：

- `.git` 和大构建目录会让快照膨胀很多倍。
- 代码工作文件、Skill、Memory、Plan/Task、CodeReview baseline 需要保留。
- 配置正文由 WorkspaceConfigService 管，不应由会话快照双写。

### 7.6 TOS 快照读写

`TosRemoteSnapshotClient`：

- object key = `<prefix>/<snapshotId>.tar`
- 当前 prefix 为 `md-agent-platform/sandbox-snapshots/`
- upload 先把流做 normalize/filter 到临时 tar，再 PUT TOS。
- download 支持最大 hydrate 字节限制，防止超大快照打爆内存/磁盘。
- exists 用于判断 TOS 快照是否真实存在。

### 7.7 Claim 消失后的恢复

`SessionReusableKubernetesSandboxClient.resume()` 先 GET Claim：

- Claim 存在且未 deleting -> 继续 resume。
- Claim 不存在/已删除 -> 抛 `SESSION sandbox claim no longer exists`。
- 上层 SandboxManager 捕获后回退“新建 Claim + 用 StateStore 的 snapshot.id 从 TOS hydrate”。

真实案例 `console-adc20448`：

- 状态指针 Claim：`as-sbx-612266e140b94d0fb4e0`
- Snapshot：`21ccf209-5e66-49f7-b7b1-424c6dfe7f89`
- 13:43:53 日志“销毁前快照已保存”，13:43:55 才删除 Claim。
- 删除后查询工作区 `code/`，返回 `source=TOS_SNAPSHOT`，能列出 `digiops/lms/mindigital-risk/_rebuild`。

### 7.8 工作区四种视图

`WorkspaceRuntimeService` 的 source：

| source | 含义 |
| --- | --- |
| LIVE_SANDBOX | 运行中 Claim 直接读 |
| LIVE_MIXED | LIVE + PVC 本地 memory |
| TOS_SNAPSHOT | Claim 没了，从 TOS 快照读 |
| MIXED | TOS 快照 + 本地 memory |
| LOCAL | 只读本地运行态文件或非 Sandbox 模式 |

当前用户可见运行态路径配置为 `code/`、`memory/`、`MEMORY.md`。

### 7.9 可维护配置

```text
控制面配置 revision
 -> TOS immutable object
 -> MySQL 保存当前指针、version、checksum
 -> WorkspaceConfigSyncMiddleware
      每次 Agent 调用前读 Sandbox revision marker
      不一致则下载 TOS 配置并上传到 Sandbox
      成功后更新 marker
      同步失败则中止调用
```

- 更新带 `expectedVersion`，冲突返回 409，避免覆盖别人修改。
- 回滚写入新 revision，不修改历史对象。
- 本地模式直接读写 host workspace；Sandbox 模式配置存 TOS。

### 7.10 代码改动审查

`CodeReviewService`：

1. Harness 首次修改代码前，扫描 `/workspace/code` 下 Git 仓库，记录每个 repo HEAD 为 baseline。
2. 指定 run 读 baseline。
3. diff 对比 baseSha 与当前工作区：
   - committed
   - staged/unstaged
   - untracked
   - rename
   - additions/deletions
4. 单文件返回旧/新内容和 unified patch。
5. 报告缓存在 `.md-platform/` 下，进入快照 allowed path，Claim 销毁后仍能从 TOS 展示摘要。

边界：当前只对 `/workspace/code` 的 Git 仓库生效；二进制/大文件截断。

### 7.11 Chat Artifact

不是“模型说生成了文件”就算有文件，Artifact 以数据库 READY 元数据为事实：

```text
artifact tool
 -> 生成 operationKey（幂等）
 -> 事务检查配额、会话/轮次文件数
 -> INSERT UPLOADING 元数据 + 预留配额
 -> PUT TOS <artifactPrefix>/<artifactId>/content
 -> UPDATE READY + size/sha256/object version
 -> SSE artifact 帧
 -> GET download 只接受 READY 且未过期
 -> 返回短时 presigned URL
```

- metadata 是授权事实；TOS 里有对象但 DB 不是 READY 不允许下载。
- quota 按 owner 统计，避免单人无限上传。
- cleanup job 处理 EXPIRED/DELETING 并释放配额。

---

## 8. 可观测性与用量分析

### 8.1 业务 Trace

原来的单体 `AgentRunTraceMiddleware` 已拆分为共享 `AgentTraceRuntime/AgentTraceRegistry` 与四个职责 Middleware：

- `AgentLifecycleTraceMiddleware`：Agent 生命周期与错误收口
- `AgentReasoningTraceMiddleware`：推理阶段、模型用量和上下文指标折叠
- `AgentActingTraceMiddleware`：工具/子 Agent 调用事实
- `AgentControlEventTraceMiddleware`：人工确认、停止、上限、Hint 与白名单 `context_build`

业务 Trace 记录：

- run 级：agent、kind、session、user、source、status、token、errorCode
- stage 级：AGENT / REASONING / ACTING / CONTROL / SUBAGENT
- 子 Agent、工具、模型、上下文策略与指标
- workflowRunId/workflowNodeKey、parentRunId/taskId 异步子链
- 前端链路树按主 Agent 动作展开，子 Agent 派发可继续展开下级全部动作；关键节点与全部节点视图使用同一份事实事件投影

`AgentTraceRegistry`：

- 内存保留最近约 200 个 run，用于实时 SSE。
- 未命中会回 MySQL 补齐。
- `AsyncTraceStore` 有界队列默认 20,000、批大小 500、单消费者保序。
- 队列满允许丢观测并计数告警，不阻塞 Agent。
- `md_agent_run_event` 归档保留默认 30 天。

### 8.2 Trace SSE

- `TraceEventStream` 支持 `after/before/Last-Event-ID` 游标。
- 实时通知主通道是进程内唤醒，另有约 5 秒兜底轮询。
- 每 15 秒心跳。
- run 结束后 SSE 不主动关闭，因为结束本身是事件；关闭会导致浏览器重连。
- 前端只在 run 终态或页面离开时主动断开。

### 8.3 OpenTelemetry 当前链路

```text
Spring/Java 应用 OTLP
 -> otel-collector:4317/4318
 -> memory_limiter
 -> filter/drop_noise
 -> tail_sampling
 -> otlphttp/apm
 -> APM Server(18200)
 -> Elasticsearch
```

Collector 关键策略：

- 丢弃高频低价值 span：security filter chain、actuator health、Quartz SQL 等。
- tail sampling：
  - ERROR 全采
  - latency > 1s 全采
  - `gen_ai.operation.name` 为 invoke_agent/chat/execute_tool 全采
  - 其他业务 10% 概率采样
- memory limiter 128MB，spike 32MB。

当前没有部署 Prometheus，原因是演示服务器内存有限；业务 Trace 落 APM/ES，应用内部仍用 Micrometer 维护 counter/gauge，但没有完整外部时序库。

### 8.4 requestId、traceId、runId

| 标识 | 范围 | 生成方 |
| --- | --- | --- |
| requestId | 单次 HTTP 调用，可跨 Gateway/Agent/异步线程 | RequestContextWebFilter/网关透传 |
| OTel traceId | 一次分布式调用链 | OpenTelemetry |
| runId | 一次 Agent 执行 | TraceRunIdGenerator/Coordinator |

MDC 在 Reactor/线程池边界必须显式传播，否则异步工具/归档日志会丢 requestId。

### 8.5 Analytics facts

- `md_model_call_fact`：provider/model/run/agent/user/token/cache/latency/status/error
- `md_tool_call_fact`：tool/run/agent/user/duration/status/error
- `md_audit_log`：预留了操作审计表

事实写入异步、有界队列，用于概览、成本、工具排行和运营分析。

当前缺口：`md_audit_log` 实际为 0。控制面操作审计还不能作为“已落地能力”讲，只能说模型/工具用量事实已运行，审计模型已建表但未形成使用数据。

---

## 9. RAG 知识库

### 9.1 为什么用异步任务

PDF、Word、图片、视频解析和 VLM/Embedding 可能耗时几分钟，不能占 WebFlux 请求线程。

当前线程池：

```text
core = 2
max = 4
queue = 200
reject = AbortPolicy
```

### 9.2 异步入库状态机

```text
上传
 -> multipart 临时文件移动到本机 staging 目录
 -> INSERT md_rag_ingestion_task QUEUED
 -> executor.execute(run)
 -> QUEUED -> PARSING
 -> ANALYZING_MEDIA（如有图片/视频）
 -> EMBEDDING
 -> INDEXING
 -> SUCCEEDED/FAILED
```

状态更新使用 CAS/workerId，防止同任务被多个 worker 重复消费。

### 9.3 多模态处理

- PDF：Reader 解析文本，同时提取图片/视频资源。
- Word/纯文本：解析正文。
- 图片/视频：资源写 TOS，调用 OCR/视觉分析器补充文本。
- `RagMultimodalDocumentProcessor` 输出统一 `RagChunk`。

### 9.4 当前异步任务的致命边界

当前 executor 是单 JVM 内存线程池，上传文件先写本机 staging，没有：

- DB claim/lease worker
- 定时 reclaim
- 进程重启后的 QUEUED/PARSING 自动重试
- 多实例共享 staging

结果：应用在 PARSING 时重启，数据库任务会永久停在 PARSING。当前线上 9 个任务中 4 个卡在 PARSING、2 个失败、3 个成功，正暴露这个缺口。

生产化方案：

```text
任务表作为队列
 -> worker_id + lease_expires_at 领取任务
 -> heartbeat/续租
 -> 过期任务标记 ORPHANED 并重新排队
 -> 输入文件先持久化 TOS
 -> 幂等 stage + retry/backoff
 -> max attempts
```

### 9.5 索引写入

`RagIndexer`：

1. 标准化/清洗文本、保护代码块、过滤目录和低质量 chunk。
2. SHA/去重。
3. 每篇文档生成 summary sparse vector。
4. 每个 chunk 生成 dense vector。
5. bulk 写 ES `doc_vector`。
6. 新 chunk 成功后按 `parentDocId + != syncRunId` 清理旧批次。
7. 清理失败只告警，不把新批次入库判失败。

### 9.6 三路召回 + RRF

```text
query
 -> 尝试 embedding
    失败 -> 降级纯 BM25
    成功 ->
      BM25(title^2, content, summary)
      sparse(summarySparse)
      dense kNN(contentDense)
      三路 CompletableFuture 并行
 -> 每路按排名计 1/(rrfK + rank)
 -> 按 chunkId 累加
 -> 同一 parentDocId 最多保留 N 个 chunk
 -> TopN
```

为什么 RRF：三个检索器分数量纲不同，直接加权难调；RRF 只用排名，鲁棒且易解释。

### 9.7 问答模式与权限边界

- MODEL 模式：服务端检索一次，固定 `modelRef` 生成。
- AGENT 模式：服务端检索一次，把证据交给 Agent 生成；当前不是自主多轮 Agentic RAG。
- 回答记录 `md_rag_answer_record` 保存 query、来源、耗时、token，可复盘。
- 当前读取是平台共享，删除按 owner/管理员；不是完整文档级 ACL。

---

## 10. 质量评测

### 10.1 三层模型

```text
Case：输入、目标、维度、expected、checks
Run：Case 集合、目标版本快照、baseline、状态、聚合结果
Result：答案、traceRunId/ragQueryId、evidence、checks、judge、耗时/token
```

### 10.2 执行必须复用真实链路

- AGENT -> `ChatStreamService.evaluate()`
- HARNESS_AGENT -> 同一 Harness 执行链
- RAG MODEL/AGENT -> `RagAnswerService.answerForEvaluation()`
- WORKFLOW -> `WorkflowEngine.run()`

原因：要评的是 Prompt + Model + Tools + Skills + SubAgent + RAG + Workflow 的组合结果，不是单独评基模。

### 10.3 确定性 Check 与影子 Judge

确定性：

- EXECUTION_SUCCESS
- ANSWER_CONTAINS / ANSWER_NOT_CONTAINS
- TOOL_REQUIRED / TOOL_FORBIDDEN / TOOL_SEQUENCE
- SKILL_REQUIRED / SUBAGENT_REQUIRED / SUBAGENT_MODE
- MAX_STEPS / MAX_ELAPSED_MS
- SOURCES_INCLUDE / CITATIONS_VALID / EXPECT_NO_ANSWER

LLM Judge：

- 只在显式 `LLM_RUBRIC` 时执行。
- `judge` 字段记录结果，`shadow=true`。
- 当前不参与 pass/fail 门禁，避免未校准 Judge 干扰。

当前边界：

- 一期一次 Run 串行执行，控制成本和复杂度。
- 每个 Case 使用独立 session，防上下文污染。
- Run 保存 Agent/Prompt/Model/Tool/Skill/MCP 版本快照。
- 当前线上仅 1 个 TOOL Case，覆盖远不够，是面试前最值得补的数据/证据。

---

## 11. 定时任务与工作流

### 11.1 Quartz Schedule

```text
Quartz Cluster Trigger
 -> PlatformAgentQuartzJob
 -> ScheduleExecutionService
 -> create schedule run
 -> AgentManager.stream()
 -> 权限/Sandbox/State/Trace
 -> SUCCEEDED/FAILED/SKIPPED/TIMEOUT/ORPHANED
```

关键设计：

- DB 定义事务提交后再同步 Quartz，避免 DB 回滚但触发器已生效。
- 启动 `reconcileAll()` 修复 DB 与 Quartz 漂移。
- 并发策略：
  - SKIP：有活跃锁就跳过本次
  - PARALLEL：允许重叠
- 会话策略：
  - PER_RUN
  - SAME_DAY
  - STABLE
- 无人值守遇到 ASK：直接 `APPROVAL_REQUIRED`，不能无限等人工。
- misfire：DO_NOTHING / FIRE_ONCE。
- 固定延迟按上一轮结束时间计算下一次，避免堆积。

当前数据：0 个 schedule 定义、0 次运行，说明实现有了但未被真实使用。

### 11.2 Workflow 当前是第一版最小闭环

支持节点：

- AGENT：调用一个已装配 Agent
- CONDITION：按条件选择第一条成立出边
- JOIN：汇合 taken 入边结果

执行模型：

```text
published revision snapshot
 -> 校 DAG
 -> seed 所有节点 PENDING
 -> Kahn 拓扑排序
 -> 顺序逐节点执行
 -> 边状态 PENDING/TAKEN/SKIPPED
 -> fail-fast
 -> 未走到节点保持 PENDING
```

不变量：

- 定义发布版本在运行开始后冻结，不被并发新发布改变。
- 必须无环、入口唯一、全部节点可达。
- condition 出边按 spec 声明顺序求值，取第一条为真，相当于 if/else-if。
- condition 没分支命中 -> 明确 `NO_BRANCH_MATCHED`，不静默停止。
- JOIN 当前只支持 all。
- Agent 节点输入 = 本步说明 + run input + 所有 TAKEN 上游结果（单节点截断 4000 字）。
- 节点 traceRunId 独立生成，带 workflowRunId/workflowNodeKey，可点进 Agent Trace。

表达式：

- 自研受限解析器，不引入 CEL。
- 支持 `||`、`&&`、比较、`!`、括号、路径。
- 支持根：`input.*`、`run.input.*`、`run.variables.*`、`node.<key>.text/state/type`
- 不支持函数、算术、下标，不能执行脚本。
- 数字比较按数值，不按字符串；不兼容类型明确报错。

当前限制：

- 无并行节点、timer、循环、字段级映射、continue 策略。
- 同步阻塞执行，Controller 必须切 boundedElastic。
- 当前线上 0 个 workflow 定义，4 条旧 smoke run 对应已删除定义。

---

## 12. 前端控制台工程细节

### 12.1 Chat 流式渲染

- `useChat` 仍是模块级 per-agent store，但 2026-12-26 已按职责拆分：
  - `chatPersistence`：活跃 run、sessionStorage 恢复和执行步骤缓存
  - `chatExecutionSteps`：Harness 步骤/详情状态机
  - `useChatAttachments`：图片与文档校验、Base64 读取
  - `useChatConfirmation`：本地确认弹窗、全局确认壳层接管
  - `useChatScroll`：贴底跟随、历史定位横杆和向上翻页滚动修复
- 每个 agent 有独立 `AbortController`，停止只影响当前 agent。
- SSE delta/thinking 先进入缓冲，每 50ms flush 一次，合并同类型 chunk，避免每帧触发 Vue 响应式树。
- 早期消息 Markdown 延迟渲染，配合 `content-visibility:auto` 减少长会话布局成本。
- 执行步骤缓存在 sessionStorage，最多保留约 80 个 turn。
- 后台 run 的 `runId/sessionId/userId` 也持久化在 sessionStorage，刷新后尝试 `attachRun` 恢复。
- 左侧会话有“最近定位刻度条”，根据滚动位置计算 active turn。

### 12.2 页面保活

- AppShell 用 `<keep-alive :max="20">` 保留页签状态。
- `usePageActive()` 在 deactivated 时关闭轮询/SSE。
- 页签列表写 sessionStorage，刷新后恢复。
- 当前仍有优化空间：`EvaluationPage` 的 4s/10s/2.5s 轮询、`ChatSessionList` 的 2s/10s 轮询并非全部接入 active 门控；打开很多页签时可能产生后台负载。

### 12.3 当前部署

- 前端静态资源打包成单镜像，Nginx 负责 SPA fallback、API proxy、SSE proxy buffering off、长连接 timeout 1h。
- 镜像固定 tag，避免 latest 漂移。
- Agent 平台部署为独立镜像和 Pod，前后端/网关/IAM 不是单进程合并。

前端工程同时完成了两项收敛：

- 新增 workspace 包 `frontend-core`，统一 session/JWT、401 单飞换票、HTTP 错误、URL 查询串和基础设计 tokens；Agent、Data Hub、门户、人事和客服组件复用同一套实现。
- 日常测试与慢速冒烟分层：
  - `npm run test:frontends`：各 workspace 日常单测，排除 118 条全路由冒烟。
  - `npm run test:routes -w agent-control-plane-console` 或 `npm run test:frontends:all`：额外运行全路由冒烟。
  - 全量冒烟约需 2 分钟，因此不阻塞日常反馈。

---

## 13. 当前数据为什么仍会被看成 Demo

### 13.1 正面证据

- 390 个 run、149 个 session
- 5,747 次模型调用，错误率约 0.12%
- 8,221 次工具调用，其中 7,922 次成功
- 已产生真实 TOS Artifact、代码 diff、取消、恢复、审批和 RAG 数据
- `run-20261226t040724926z-lkqz5i` 产生真实 HARNESS 上下文压缩：50 条消息压成 summary + 22 条尾消息，并在链路出现控制节点
- Flush 同步写入 `memory/2026-12-26.md`，不是只停留在内存或 Trace 文案

说明这不是空壳 Demo。

### 13.2 明显短板

| 问题 | 实际数据 | 风险 |
| --- | --- | --- |
| 单用户集中 | 绝大多数 run 仍来自 admin 和 console 来源 | 像单人演示/内部试验 |
| 外部渠道少 | 企微、飞书真实 run 很少 | 渠道能力没有足够线上流量验证 |
| 测试污染 | 仍有已删除 Agent、验证 run 和测试命名残留 | Trace / 会话列表直观印象差 |
| 状态表残留 | 历史 Agent 改名/删除曾留下无对应定义的状态表 | 研发环境治理仍不完整 |
| 命名 Demo 化 | `yanshi_agent/演示agent`、`yanshi_test`、`*_test`、`*_e2e` | 评审直观印象差 |
| 治理未运行 | 1 个数据角色、1 个成员、1 条权限规则、0 模型配额 | 可说设计，缺少运行证据 |
| 审计缺失 | `md_audit_log=0` | 不能声称有生产审计闭环 |
| 评测少 | 1 个 Case、3 次 Run、名称“第一次测试/第二次测试/test v1” | 无法证明质量稳定 |
| 调度/工作流空 | 0 个定义；4 条旧 workflow run | 能力未被真实使用 |
| RAG 稳定性 | 历史上出现过 PARSING 卡住和失败任务 | 暴露内存任务队列缺少 reclaim |
| 运行终态一致性 | 历史上出现过 stale RUNNING / ORPHANED，现有租约回收和终态 reconcile 兜底 | 仍需持续巡检与告警证明可靠性 |

### 13.3 面试定位

最可信的表达：

> 这是一个完成 PoC、进入内部试点的 Agent 平台，具备真实执行数据，但还不是生产级。它已经解决运行控制、上下文、Sandbox 和观测等工程问题；当前明确的生产化缺口是用户数据隔离、审计、评测覆盖、HA、成本配额和测试数据治理。

不要把它说成：

- 已支持完整多租户
- 已实现完整数据隔离
- 已是高可用多副本生产集群
- 已有完整审计闭环
- 所有 RAG 任务可恢复
- 评测覆盖充分
- 支持任意工作流/并行节点

---

## 14. 四个高价值 STAR 工程故事

### 14.1 SSE 跑完不结束/会话一直处理中

**S**：run 已成功，页面仍转圈、SSE 不收口，执行表还停在 RUNNING。

**根因**：

- HTTP 连接与长任务执行生命周期绑定。
- 辅助进度流与主 Agent 流直接 merge，辅助流不结束会拖住主完成信号。
- Trace 完成和执行表收口是两个异步事实，缺兜底 reconcile。

**Action**：

- detach 执行与 SSE 观察者，首帧 runId，后端 replay sink 持有源订阅。
- 主 Agent 完成作为主完成信号。
- `usingWhen` 保证租约清理先完成。
- 发 done 前用 `reconcileExecutionTerminal()` 幂等兜底执行表状态。
- 前端终态立即断开 SSE 并释放输入状态。

**Result**：页面、执行表、Trace 三方终态一致；刷新可 attach/回放。

### 14.2 Sandbox 快照与销毁一致性

**S**：代码工作区几十 MB，如果每轮结束都上传 TOS，SSE 延迟高、费用高；直接删 Claim 又可能丢代码。

**Action**：

- SESSION Claim 默认复用，run 结束只关连接。
- touchClaim 刷新 last-used。
- 空闲 30 分钟后由 CleanupJob 统一 tar 上传 TOS。
- 上传失败不删除；快照过滤掉 `.git/node_modules/target` 等大目录。
- snapshotId 持久化在 StateStore，Claim 消失后 resume 失败回退 TOS hydrate。

**Result**：运行热数据、快照、可恢复性和成本之间取得平衡。

### 14.3 取消与审批跨 Pod 一致性

**S**：用户在 Pod A 点停止，执行可能由 Pod B 持有；审批可能被两个管理员同时提交。

**Action**：

- 执行表 owner_instance + 30s lease/10s heartbeat。
- cancel API 只写 `CANCEL_REQUESTED`，owner 每秒轮询并触发 interrupt。
- 终态必须 owner 条件更新。
- 审批工单服务端保存参数快照，`UPDATE ... WHERE status=PENDING` 一次性消费。

**Result**：取消幂等、审批不重复、旧 owner 不能覆盖新 holder。

### 14.4 环境多实例与工具路由

**S**：同一环境分组绑定多个实例，模型不知道选哪个，容易猜错；每个工具重写实例解析成本高。

**Action**：

- `list-environment-instances` 只暴露安全元数据。
- 所有环境工具统一 optional `instance`。
- ToolCallInterceptor 把 instance 放当前调用上下文，Registry 统一解析。
- 多实例无 default 必须显式指定；错误返回可用实例。

**Result**：模型可通过自然语言匹配展示名并传 code，不暴露地址和凭据，也不需要逐个工具重复实现。

### 14.5 Harness 上下文压缩可观测

**S**：REACT 能展示裁剪前后 Token 和丢弃消息数，但 HARNESS 的框架 Compaction 在链路里看不到；页面只能看到预算和 `estimate` 前后相等，甚至可能把真实压缩误读成“未压缩”。

**根因**：

- `CompactionMiddleware` 由 AgentScope Harness 内部创建并交给 `HarnessContextBuilder`，平台没有替换点。
- 框架不会为压缩单独发业务事件，但会在 `ModelRequestPreparer.prepareObserved()` 后发 `CustomEvent("context_build")`，载荷含 `context_manifest`。
- 平台此前为去噪删除了通用 CustomEvent catch-all，所以 `context_build` 也被忽略。

**Action**：

- 不回退通用 catch-all，只白名单 `context_build`。
- 解析 `ContextManifest.transforms`，仅在包含 `history_compaction` 时写链路。
- 写 `control.observed` 控制节点“HARNESS 上下文压缩”，输出 `harness_compaction`、最终估算 Token、预算、计数方式、是否精确和处理动作。
- 补后端事件/翻译测试与前端中文指标投影，并用真实 50 条消息阈值触发 E2E 验证。

**Result**：真实 run 出现 STARTED + COMPLETED 两条压缩节点；普通无压缩 `context_build` 不产生节点，既保留可观测性也不污染链路。

---

## 15. 高频面试题与高分回答

### Q1：为什么不能只做一个 `/chat`？

生产 Agent 的复杂度在模型调用之外：发布与热装配、同会话串行、长任务取消、断线恢复、审批暂停、上下文预算、Sandbox、文件持久化、权限、观测和评测。`/chat` 只是入口，真正难点是运行时治理。

### Q2：为什么控制面和运行面要分？

控制面变化低频，强调版本、发布、回滚；运行面变化高频，强调同步状态、租约、并发控制。混在一起会让定义更新和运行收口互相干扰。

### Q3：为什么同一会话要用 MySQL 唯一索引，不用 Redis 锁？

- 执行控制状态本身要持久化，重启后还要回收 ORPHANED，MySQL 表同时承担状态机和锁。
- 唯一活跃键是数据库原子约束，不依赖额外组件。
- 代价是并发竞争和锁表压力；规模更大时可加 Redis 缓存/分片，但最终仍需要 fencing/owner 校验。

### Q4：租约丢失但旧执行还在跑怎么办？

- heartbeat 续租失败触发本地 interrupt。
- 新 owner 只有等旧租约过期后才能回收并插入新记录。
- 旧 owner 的终态更新带 owner 条件，无法覆盖新 holder。
- 这是“软 fencing”；若要更强，可加单调 fencing token 并传给下游资源。

### Q5：为何取消要两阶段？

用户“点了停止”和“执行真的停止”是两个事实。`CANCEL_REQUESTED` 记录意图，owner 确认退出后写 `CANCELLED`，避免把取消误报为系统失败，也便于排查失联任务。

### Q6：执行表和 Trace 表为什么分开？

执行表是同步控制事实，不能丢；Trace 是观测旁路，队列满允许丢并告警。两者 SLA 和状态词不同，混表会让业务可靠性依赖观测系统。

### Q7：detach run 有什么坑？

- replay buffer 在单 Pod 内存，Pod 重启后不可 attach。
- 必须限制 retention，否则长 session 内存泄漏。
- 重连需要身份校验，当前只允许同一 user attach。
- 真正生产多副本需要 Redis Stream/Kafka/数据库事件表等共享事件通道。

### Q8：为什么 ReAct 和 Harness 上下文策略不同？

ReAct 目标是轻量、有界、不长期记忆；Harness 面向长任务和文件，需要官方 Compaction/Eviction/Memory 体系。两套策略不能简单互换。

### Q9：上下文压缩会不会破坏工具调用？

Harness `findSafeCutoffPoint` 遇 TOOL 会前移到对应 ToolUse 消息，最终还 validate tool pairs；平台 ReAct 按 USER 边界删完整轮次。目的是不产生孤立 tool call/result。HARNESS 确实执行 `history_compaction` 时，`context_build.context_manifest` 会被投影成链路中的“HARNESS 上下文压缩”节点。

### Q10：Eviction 和 Prune 区别？

- Eviction：大工具结果写文件，上下文放 preview+路径，完整内容可恢复。
- Prune：旧工具结果直接在上下文里缩成 preview，有损。

### Q11：Memory Flush 为什么只写 daily ledger？

多个 run 并发写 curated `MEMORY.md` 会互相覆盖、难以做质量校验。先 append 每日 ledger，再由单线程/watermark 的 consolidation 去重合并写 MEMORY.md。默认 `flushBeforeCompact=true`，压缩前会同步尝试 Flush 即将删除的旧 prefix；`__compaction_summary__` 本身只进 AgentState，不等于长期记忆。

### Q12：怎么保证 Tool Result 不挤爆上下文？

三层：Harness eviction 外置、compaction prune、ContextSelection/ReAct emergency trim；同时用 token budget 硬限制和 overflow 重试。

### Q13：Sandbox 路径安全怎么做？

Runtime/PathGuard 归一 workspace 相对路径，拒绝 `..`、控制字符、越出 root；写入检查 symlink；命令固定工作目录并有 timeout/output/upload 上限。

### Q14：为什么每轮不把工作区上传 TOS？

大仓库每轮 tar+上传会拖慢主链路、浪费带宽。SESSION Claim 存活时工作区就是权威热数据；只在空闲销毁前做一次快照，SnapshotFilter 对大目录过滤。

### Q15：上传 TOS 失败会删除 Claim 吗？

不会。CleanupJob 顺序是持久化成功后才 delete；缺 snapshot-id/sandbox-name、tar 非 0、TOS 失败都会保留 Claim 等下轮重试。

### Q16：Claim 已经被删，下一轮怎么恢复？

resume 先检查 Claim 不存在即抛错，上层回退新建 Sandbox；StateStore 的 `_sandbox_state.snapshot.id` 提供 TOS 对象 ID，新 Sandbox 再从 TOS hydrate。

### Q17：为什么配置和会话快照分离？

配置是可维护、可回滚的小对象，用 TOS revision+MySQL pointer；快照是运行时大目录。配置若进入快照会被旧快照回写，形成双源；同步中间件通过 revision marker 保证下一次调用使用最新配置。

### Q18：Artifact 为什么数据库先 UPLOADING？

先预留配额和幂等操作键，避免并发重复上传/超配额；TOS 成功后切 READY。下载只认 READY 元数据，TOS 中的孤儿对象不构成授权。

### Q19：平台权限和数据角色区别？

平台权限是功能级：能不能用 Agent API；数据角色是实例级：能不能用这个 Agent/Prompt/Model/Tool/Skill/MCP。Agent 调用必须递归校验依赖，防间接越权。

### Q20：为什么审批参数存服务端快照？

前端参数可被篡改。工单保存原始 ToolUseBlock，审批只决定 allow/deny；条件更新 PENDING->CONSUMED保证跨副本一次消费，恢复仍以原申请人身份。

### Q21：工具规则为什么不用脚本/CEL？

当前需求只涉及确定性字段比较；自研受限 key=value 语法更易校验、可解释、无代码执行面。复杂策略可后续换 CEL，但调用入口已隔离。

### Q22：RAG 为什么三路召回？

BM25 擅长专有名词/精确词，sparse 擅长主题，dense 擅长语义改写。三路并行 + RRF 只依赖排名，避免不同分数量纲难融合。

### Q23：RAG 的旧 chunk 怎么避免和新 chunk 混？

每轮 syncRunId 不同；先写新批次，成功后删除同 parentDocId 下 syncRunId 不等的旧 chunk。清理失败不反过来判新索引失败。

### Q24：当前 RAG 任务为什么会卡 PARSING？

当前 executor 是 JVM 内线程池、staging 在本机、没有 DB lease/reclaim；处理中重启后没有 worker 再消费。正确修复是持久任务队列 + 租约 + 过期重领 + TOS 输入幂等。

### Q25：评测为什么复用真实链路？

只有真实链路才能采到工具序列、Skill、SubAgent、RAG 来源、引用和 Trace。直接调模型只能评答案文本，不能评 Agent 系统。

### Q26：LLM Judge 为什么只做 shadow？

Judge 有偏差、漂移、成本和不稳定 JSON；先用确定性规则做门禁，Judge 记录影子分数，经人工校准后再决定是否纳入门禁。

### Q27：Trace 为什么允许丢？

观测是旁路，队列有界，满时丢并计数告警不会拖垮 Agent；执行状态不能丢，所以两者隔离。

### Q28：SSE 和 WebSocket 为什么选 SSE？

Chat/Trace 是服务端单向推送，SSE 简单、走 HTTP/2、易穿透代理，支持 heartbeat/游标；客户端命令走普通 POST（取消、确认），不需要 WebSocket 双向协议。

### Q29：requestId、traceId、runId 区别？

requestId 是一次请求链路；traceId 是 OTel 分布式 span 树；runId 是一次 Agent 执行，也是租约、Trace 和恢复的主键。

### Q30：多 Pod 后最先出什么问题？

- 控制面缓存/热装配漂移：需 Redis pub/sub 或 revision 广播。
- detached chat replay 和 Trace 内存/SSE 唤醒在单 Pod。
- PVC/RWO 与本地 staging 不共享。
- 定时 Quartz 已支持集群，但执行表/lease 仍必须全链路正确。
- 会话数据隔离和审计必须补齐。

### Q31：当前架构如何扩展到生产？

1. 用户数据隔离 + 审计。
2. RAG 持久任务队列。
3. 评测集扩充和自动门禁。
4. 多 Pod 控制面广播、共享事件总线、共享文件/staging。
5. SLO、告警、限流、模型配额、成本治理。
6. HA、备份、容灾和容量压测。
7. 清理测试/演示数据，建立灰度与告警。

### Q32：这个项目最难的工程问题是什么？

不是把模型接进来，而是让不确定、长耗时、会调用副作用的 Agent 在主流程可取消、可恢复、可隔离、可解释，并且出故障时能明确哪份状态是事实。

### Q33：为什么只记录 `context_build`，不记录所有 CustomEvent？

此前通用 CustomEvent catch-all 会把未知 schema 的扩展事件全部写进链路，造成噪声。现在保留“默认忽略”，只白名单官方 `context_build`，并进一步要求 `context_manifest.transforms` 含 `history_compaction`。这样节点存在本身就是“本轮确实压缩过”的事实，不依赖日志猜测。

### Q34：`mixed-text-2.5chars-media-2048-v1` 是什么意思？

是框架近似 Token 估算规则：文本/Thinking 按 `ceil(字符数 / 2.5)`，工具调用/结果加固定协议开销，非文本媒体块每块固定 2048 Token，每条消息固定加 12 Token，每个工具 Schema 固定加 16 Token 再按 JSON 字符数估算。`exact=false`，只用于预算和压缩阈值，真实成本以模型返回 usage 为准。

---

## 16. 故障排查速查

| 现象 | 第一现场 | 常见原因 | 机制 |
| --- | --- | --- | --- |
| 同一会话提示执行中 | `md_agent_run_execution` | 旧 run 未收口/租约未过期 | `uk_active_session` |
| 点停止后仍执行 | status=CANCEL_REQUESTED | owner 未轮询/线程未响应 interrupt | 两阶段取消 |
| 页面跑完仍转圈 | run table vs execution table | 执行收口未完成/SSE 未 done | reconcile + detached |
| 刷新后过程消失 | replay buffer/session history | Pod 重启或超过2分钟 retention | attach/history |
| 审批提交两次 | confirmation status | 条件消费冲突 | PENDING->CONSUMED |
| 文件丢失 | `_sandbox_state.snapshot.id` | Claim 删除前快照失败/对象被清理 | fail-closed cleanup |
| 工作区代码看不到 | SnapshotFilter allowed | `.git`/大目录被排除，code/被保留 | filter policy |
| 配置不生效 | revision marker | config sync 失败或缓存旧 revision | ConfigSyncMiddleware |
| RAG 一直解析 | task status/PARSING | 实例重启，内存 executor 丢任务 | 目前缺口 |
| Trace 缺节点 | async queue metrics | DB 慢导致队列满丢弃 | 有界异步归档 |
| 文档召回差 | BM25/sparse/kNN | embedding失败/重复chunk/索引过期 | RRF + fallback |
| 工作流节点不执行 | edge state | condition未命中/上游SKIPPED | taken/skipped |

---

## 17. 三天面试突击安排

### 周五晚上：主线与数据清障

1. 背 90 秒项目介绍和总图。
2. 读 `ChatStreamService -> AgentRunCoordinator -> MyBatisAgentRunExecutionStore`。
3. 整理并清理/隔离明显测试数据。
4. 记录真实指标基线。

### 周六：核心机制

1. 控制面/Publish/Reload。
2. 权限与 Approval。
3. ReAct Context Guard + Harness 上下文。
4. Sandbox idle cleanup/TOS 恢复。
5. 手工复述四个 STAR 故事。

### 周日：扩展与模拟

1. RAG、评测、工作流、Schedule。
2. OTel Collector 采样与 ES。
3. 34 个问题抽背。
4. 做一次 30 分钟模拟面试，录音检查是否说过头。

### 周一下午前

1. 只复述总图、四个 STAR、生产化缺口。
2. 检查演示账号、关键 run、关键页面。
3. 不再高风险开发。

---

## 18. 最终记忆版

```text
定位：
  内部试点 Agent 运行治理平台，不是纯 Demo，也不是生产 HA 完成态。

控制面：
  DB Bundle -> Resolver -> Definition -> Builder -> AgentManager
  先落库后定向热装配；build成功再替换；回滚写草稿。

执行：
  所有入口 -> AgentManager.stream
  Chat detach + replay SSE
  MySQL uk_active_session + owner lease + heartbeat
  cancel: REQUESTED -> CANCELLED
  confirmation: 服务端快照 + 条件消费 + 原申请人恢复

上下文：
  ReAct: 硬上界守卫，同步写回 State
  Harness: Eviction + Prune + Compaction + Flush + Consolidation
  工具配对、最新 USER 消息不可破坏
  真实 history_compaction -> context_build whitelist -> HARNESS 上下文压缩节点
  估算规则 mixed-text-2.5chars-media-2048-v1，exact=false

Sandbox：
  SESSION 复用 Claim；30m 空闲清理前上传 TOS
  上传失败不删 Claim；StateStore 存 snapshot.id
  Claim 消失 -> resume 失败 -> 新 Sandbox + TOS hydrate

数据权限：
  JWT -> platform -> agent:use -> data role递归资源 -> tool ALLOW/ASK/DENY
  当前用户数据隔离仅完成设计，未实现

观测：
  business trace: lifecycle/reasoning/acting/control 四中间件 + memory + async queue + MySQL + SSE
  OTel: collector drop noise + tail sampling -> APM -> ES
  model/tool facts 已有数据；audit_log 仍为空

RAG：
  异步任务 + 多模态解析 + sparse/dense + BM25 + RRF
  当前内存队列无 reclaim，重启会卡 PARSING

真实数据（2026-12-27）：
  390 runs / 149 sessions / 5747 model calls / 8221 tool calls
  但 admin/console 高度集中，测试残留多，评测只有1个Case/3次Run，调度/工作流为0

收尾：
  诚实定位为“从PoC进入试点”，用真实运行和明确生产化计划证明工程能力。
```

---

## 19. 关键代码索引

| 主题 | 首选文件 |
| --- | --- |
| 总入口 | `AgentManager.java` |
| 控制面发布 | `ControlPlanePublishService.java` |
| 控制面存储 | `MyBatisControlPlaneStore.java` + `AgentControlPlaneStore.java`、`ChannelControlPlaneStore.java`、`ModelControlPlaneStore.java`、`WorkflowControlPlaneStore.java`、`ControlPlanePayloadValidator.java`、`ControlPlaneSnapshotStore.java` |
| Agent 装配 | `ConfigurableAgentBuilder.java`、`AgentToolkitAssembler.java`、`HarnessExecutionConfigurer.java`、`HarnessConfigFactory.java` |
| Chat/SSE | `AgentChatController.java`、`ChatStreamService.java`、`DetachedChatRunRegistry.java`、`ChatApprovalSupport.java`、`ChatExecutionReconciler.java` |
| 执行租约 | `AgentRunCoordinator.java`、`MyBatisAgentRunExecutionStore.java` |
| 审批 | `MyBatisPendingConfirmationStore.java` |
| 上下文 | `ReactContextGuardMiddleware.java`、`ContextPolicyResolver.java`、`AgentReasoningTraceMiddleware.java`、`AgentControlEventTraceMiddleware.java`、`HarnessExecutionConfigurer.java` |
| 权限 | `DataRoleAccessService.java`、`RuleContextCompiler.java` |
| 环境实例 | `EnvironmentInstanceToolInterceptor.java`、`EnvironmentCatalog.java` |
| Sandbox | `SessionReusableKubernetesSandboxClient.java`、`SandboxIdleCleanupJob.java` |
| TOS 快照 | `TosRemoteSnapshotClient.java`、`SnapshotFilterPolicy.java` |
| 代码 Diff | `CodeReviewService.java` |
| Artifact | `ArtifactService.java`、`ArtifactRepository.java` |
| Trace | `AgentTraceRuntime.java`、`AgentLifecycleTraceMiddleware.java`、`AgentReasoningTraceMiddleware.java`、`AgentActingTraceMiddleware.java`、`AgentControlEventTraceMiddleware.java`、`AgentRunEventTranslator.java`、`AgentTraceRegistry.java`、`AsyncTraceStore.java` |
| RAG | `RagIngestionTaskServiceImpl.java`、`IntelligentRetrievalServiceImpl.java` |
| 评测 | `EvaluationExecutor.java`、`EvaluationCheckEvaluator.java` |
| Schedule | `ScheduleExecutionService.java` |
| Workflow | `WorkflowEngine.java`、`WorkflowValidator.java` |
| 数据库迁移 | `deploy/ops/db-migrate.sh`、`md-agent-bootstrap/src/main/resources/db/migrations/` |
| 前端 Chat | `useChat.ts`、`chatPersistence.ts`、`chatExecutionSteps.ts`、`useChatAttachments.ts`、`useChatConfirmation.ts`、`useChatScroll.ts`、`ChatPage.vue` |
| 前端共享核心 | `frontend-core/src/session.ts`、`http.ts`、`url.ts`、`tokens.css` |


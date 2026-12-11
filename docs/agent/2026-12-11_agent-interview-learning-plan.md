# Agent 项目面试快速学习与代码理解规划

> 日期：2026-12-11
>
> 目标：快速理解并记忆 Agent Platform 的关键实现逻辑，能够基于当前代码回答常见 AI Agent 面试题。
>
> 适用前提：已经理解各功能“解决什么问题”，本规划重点解决“代码怎么实现、为什么这样设计、异常时怎么处理、面试时怎么表达”。

## 1. 准备目标

本阶段不以逐行阅读全部 Java 代码为目标，而是建立三层认知：

1. **系统层**：知道平台由哪些模块组成，以及请求如何在模块之间流转。
2. **链路层**：能够在白板上画出关键功能的端到端调用链。
3. **决策层**：能够解释关键设计取舍、失败处理、当前边界和后续演进。

最终做到：

- 不看文档时，90 秒内讲清 Agent Platform 的整体架构。
- 针对每个核心功能，2–3 分钟内讲清业务目标、调用链、状态变化和异常处理。
- 面对“为什么这样做”“故障怎么办”“如何扩容”等追问，能够结合当前项目回答。
- 不把未实现或部分实现的能力说成已完整实现。

## 2. 时间与产出

### 2.1 总体时间

| 阶段 | 预计时间 | 说明 |
| --- | ---: | --- |
| 代码主链路 Review | 3–5 小时 | 聚焦生产代码和跨模块调用，不陷入 DTO、Mapper 等样板代码 |
| 功能卡与面试问答整理 | 2–3 小时 | 将代码理解转换为可复述的材料 |
| 主动回忆和模拟面试 | 3–4 小时 | 白板画链路、回答追问、补齐薄弱点 |
| **合计** | **8–12 小时** | 建议分布在 3–5 天 |

如果面试时间非常紧，可使用本文末尾的“2 天压缩方案”。

### 2.2 最终交付物

1. 一张系统架构图。
2. 五张核心时序图。
3. 十一张功能卡。
4. 至少 30 道高频面试题及答案。
5. 每个核心功能的 2–3 分钟讲解稿。
6. 一份“已实现、部分实现、设计取舍、待演进”清单。

## 3. 学习优先级

### 3.1 P0：必须脱稿掌握

| 主题 | 需要回答的核心问题 |
| --- | --- |
| Agent 请求主链路 | 请求如何进入平台，如何调用模型、工具并流式返回 |
| Agent Runtime | Agent 循环如何驱动，模型和工具边界在哪里 |
| Sandbox | 沙箱如何创建、调度、执行、恢复和销毁 |
| Workspace 与 TOS | Workspace 挂载在哪里，文件如何与沙箱和快照交互 |
| Run 状态与可靠性 | 状态机、MySQL 分布式锁、租约、幂等、重试、取消如何协同 |
| HITL | 审批请求如何暂停、持久化并在重启后恢复 |
| RAG | 文档如何入库、切分、检索、生成答案并关联引用 |
| Trace | 一次请求的 Trace 数据如何产生、传播、聚合和查询 |
| 质量评测 | Case、Run、Result 如何组织，如何根据答案和 Trace 证据判定通过 |
| 权限与隔离 | 用户身份如何透传，工具、工作区和数据如何隔离 |
| 上下文管理 | 上下文如何组装、截断、压缩并避免无限增长 |

### 3.2 P1：理解原理并能说明

- Quartz 定时任务和 Agent 调度。
- 模型、工具和 Agent 的配置体系。
- 日志、指标、告警和运行概览。
- SSE 流式输出、心跳、断连和异常终止。
- Nacos 配置、部署和运行时资源限制。

### 3.3 暂不深入

- 普通 DTO、实体、Mapper 和 CRUD 代码。
- 没有复杂分支的枚举、常量和工具类。
- 前端页面实现。
- 历史部署脚本和无面试价值的配置细节。

## 4. 功能卡模板

每个 P0 功能统一整理为一页功能卡，避免零散记忆：

| 维度 | 内容 |
| --- | --- |
| 一句话定位 | 该功能解决什么问题 |
| 请求入口 | HTTP、SSE、定时任务或其他触发方式 |
| 调用链 | Controller → Service → Runtime/Handler → 基础设施 |
| 关键抽象 | 核心接口、类、配置和数据模型 |
| 状态变化 | 状态机、数据库记录、缓存和 Workspace 变化 |
| 外部依赖 | 模型、Sandbox、MySQL、Redis、TOS 等 |
| 失败处理 | 超时、重试、幂等、补偿、取消和恢复 |
| 安全边界 | 身份、权限、资源隔离和数据访问控制 |
| 可观测性 | Trace、日志、指标和错误码 |
| 设计取舍 | 为什么采用当前方案，代价是什么 |
| 当前边界 | 已实现、部分实现和未覆盖场景 |
| 面试追问 | 至少准备 5 个为什么和 5 个故障场景 |

## 5. 五天学习路线

### 第 1 天：建立系统心智模型

**学习内容**

- 阅读 [Agent Platform 文档入口](README.md)。
- 阅读 [平台架构](../architecture/platform.md)和[上下文、状态与 Workspace 模型](../architecture/context-state-and-workspace.md)。
- 从 Bootstrap、Controller、Server、Runtime 到外部基础设施梳理模块边界。
- 追踪一次普通 Agent Chat 请求。

**当天产出**

- 一张系统模块图。
- 一条 `HTTP/SSE → Controller → Service → Runtime → Model/Tool → 响应` 的端到端时序图。
- 用 90 秒口述系统整体架构。

**验收问题**

- 平台为什么拆成多个 Maven 模块？
- 请求链路中哪些模块负责协议适配，哪些负责业务编排？
- 流式响应在哪里产生，如何返回给用户？

### 第 2 天：Agent Runtime、模型和工具

**学习内容**

- Agent 循环、模型调用、工具选择和工具结果回填。
- 上下文组装、消息格式、上下文窗口保护和截断策略。
- 工具注册、参数解析、超时和异常处理。
- SSE 流式事件、Token 输出和运行结束信号。

**当天产出**

- Agent Runtime 功能卡。
- 一张 ReAct 或当前实际执行模式的循环图。
- Agent 执行过程的 2–3 分钟讲解稿。

**验收问题**

- Agent 和固定 Workflow 有什么区别？
- 模型返回非法工具参数时怎么处理？
- 如何限制最大循环次数和上下文长度？
- 模型调用与工具执行分别发生在哪里？
- 流式连接断开后结果是否还能获取？

### 第 3 天：Sandbox、Workspace、HITL 和可靠性

**学习内容**

- [Java 21 Sandbox SOP](../changelog/agent/2026-12-05_agent-sandbox-java21-sop.md)。
- [Harness 默认沙箱持久化](../changelog/agent/2026-12-06_harness-default-sandbox-persistence.md)。
- [Workspace 本地文件系统](../changelog/agent/2026-12-08_workspace-local-filesystem.md)。
- [Run 协调](../changelog/agent/2026-12-04_runtime-run-coordination-step2.md)。
- [Run 取消](../changelog/agent/2026-12-04_runtime-cancellation-step3.md)。
- [审批持久化](../changelog/agent/2026-12-04_pending-confirmation-persistence-step4.md)。
- TOS 快照上传、恢复和 Workspace 同步。

**当天产出**

- Sandbox 生命周期图。
- Workspace、TOS 和 Sandbox 的数据交换图。
- Run 状态机。
- 一张 HITL 暂停与恢复时序图。

**验收问题**

- 为什么工具执行需要沙箱？
- Sandbox Pod 异常退出后，任务如何恢复？
- Workspace 挂载在哪里，Sandbox 如何读取用户文件？
- 请求重复提交时如何保证幂等？
- MySQL 锁、数据库状态和租约分别解决什么问题？
- HITL 审批期间服务重启，执行如何继续？
- 如何取消正在模型调用或工具执行中的 Run？

### 第 4 天：RAG、Trace、评测和安全

**学习内容**

- [RAG 模块](rag-module.md)。
- [评测模块](evaluation-module.md)。
- 评测 Case、Run、Result 三层模型和状态流转。
- Agent、Harness Agent、Workflow、RAG 四类实际执行器。
- 确定性检查、Trace 证据和 LLM 影子判官。
- 目标版本快照、维度通过率、P95 耗时和版本对比。
- Trace 上下文传播、数据结构、持久化和查询。
- 模型 Token、延迟、工具耗时和失败率等指标。
- RBAC、身份透传、工作区和工具权限边界。
- Prompt Injection、工具滥用、数据外泄和沙箱隔离。

**当天产出**

- RAG 入库与问答双链路图。
- Trace 生命周期图。
- 评测 Case → Run → Result 执行链路图。
- 评测证据、确定性检查和影子判官关系图。
- 一张安全边界图。

**验收问题**

- 文档为什么要切分，切分粒度如何确定？
- 向量检索、关键词检索和混合检索有什么区别？
- 召回到错误内容时如何降低幻觉？
- 引用信息如何与最终答案绑定？
- 如何评测一个 Agent 的工具选择、Skill 加载和长任务完成情况？
- 为什么确定性检查决定通过率，LLM Judge 只做影子结果？
- 如何比较两个 Agent 或 Prompt 版本的评测效果？
- 一次 Agent 请求应该记录哪些指标？
- 如何发现并阻止高危工具调用？
- 如何防止用户通过工具读取其他工作区数据？

### 第 5 天：主动回忆和模拟面试

**学习内容**

- 不看文档画出系统图和五张核心时序图。
- 逐个功能进行 2–3 分钟讲解。
- 进行至少两轮模拟面试。
- 只查阅答不出来的部分，再次脱稿复述。

**当天产出**

- 30 道高频题答案。
- 10 个白板题。
- 薄弱点清单。
- 一版可背诵但不死记的“项目故事”。

## 6. 十一条必须掌握的代码链路

学习代码时按链路阅读，不从目录第一行读到最后一行：

1. **Agent Chat 主链路**
   - 请求入口、身份识别、Run 创建、流式响应。
2. **Agent 执行循环**
   - 上下文组装、模型调用、工具决策、结果回填。
3. **工具执行链路**
   - 工具解析、权限检查、Sandbox 调度、结果回传。
4. **Sandbox 生命周期**
   - 申请、创建、就绪、执行、快照、释放。
5. **Workspace 与 TOS**
   - 本地工作区、沙箱挂载、快照上传和恢复。
6. **Run 状态与并发控制**
   - 状态机、租约、MySQL 锁、幂等和恢复。
7. **HITL 审批链路**
   - 审批挂起、持久化、用户确认和恢复执行。
8. **RAG 链路**
   - 文档解析、切分、索引、召回、重排、答案和引用。
9. **Trace 链路**
   - Run、模型调用、工具调用和上下文的关联与持久化。
10. **质量评测链路**
    - Case 选择、目标规范化、复用执行器、证据提取、规则判定和结果聚合。
11. **权限与安全链路**
    - 身份透传、接口授权、资源授权和沙箱数据隔离。

每条链路至少记录：

- 起点和终点。
- 五到八个关键类。
- 三次关键数据转换。
- 两个异常分支。
- 一个核心设计取舍。

### 6.1 质量评测链路重点

评测模块是 Agent 平台从“能运行”走向“可验证”的关键，面试中应能完整讲清下面这条链路：

```text
EvaluationPage
  → EvaluationController
  → EvaluationRunService
  → EvaluationExecutor
  → EvaluationTargetResolver
  → Agent / Workflow / RAG 执行器
  → EvaluationExecutionEvidence
  → EvaluationCheckEvaluator
  → EvaluationResult / EvaluationRun
```

#### 核心模型

| 模型 | 作用 | 关键内容 |
| --- | --- | --- |
| Case | 稳定的评测输入 | 维度、输入、目标、预期、检查规则、标签 |
| Run | 一次批量执行 | Case 清单、目标覆盖、基线、判官模型、运行状态 |
| Result | 单个 Case 的结果 | 答案、Trace、工具、来源、检查、耗时、Token、判官结果 |

数据库对应 `md_eval_case`、`md_eval_run`、`md_eval_result`。首次访问评测 API 时由 `EvaluationSchemaStore` 幂等建表。

#### 评测维度与执行目标

当前维度为：

```text
PROMPT | TOOL | SKILL | LONG_TASK
RAG_MODEL | RAG_AGENT | RAG_AGENTIC
```

执行目标必须在 JSON 中显式声明 `type`：

- `AGENT`：普通 REACT Agent。
- `HARNESS_AGENT`：HARNESS Agent，可检查子 Agent 编排。
- `WORKFLOW`：执行一条工作流并保留节点结果。
- `MODEL`：模型目标类型已建模，但当前尚未开放独立执行器。
- `RAG + MODEL`：平台检索后由指定模型回答。
- `RAG + AGENT`：平台检索一次后交给 Agent 生成；当前不是自主多轮 Agentic RAG。

`EvaluationTargetResolver` 根据所选维度的交集校验目标类型，并检查 Agent 实际是 REACT 还是 HARNESS。执行器不相信 `agentId/modelRef` 的隐式含义，统一使用规范化后的 `EvaluationTarget`。

#### Run 级覆盖与版本快照

Case 保存默认目标，Run 可以覆盖 Agent、模型或检索数量。创建 Run 时还会保存当时的版本快照，包括：

- Agent 类型、当前版本和发布版本。
- Prompt Key、版本和发布版本。
- 工具、Skill 和 MCP 引用。
- Workflow 和模型版本。
- 快照时间。

因此同一批 Case 可以对不同版本重复运行，面试时可以把这解释成“评测结果可追溯、可复现和可比较”。

#### 执行过程

1. `POST /api/evaluations/runs` 创建状态为 `PENDING` 的 Run。
2. Controller 对 Case 目标与 Run 覆盖后的目标执行资源权限校验。
3. `EvaluationRunService` 保存目标快照，并通过 `@Async` 启动 `EvaluationExecutor`。
4. Run 进入 `RUNNING`，Case 串行执行，避免首版并发放大模型、工具和知识库成本。
5. 单个 Case 最长等待 5 分钟。
6. Agent Case 调用 `ChatStreamService.evaluate()`，复用页面对话相同的模型、工具、上下文和流式事件链路，但 Trace 来源标记为 `evaluation`，每个 Case 使用独立会话。
7. RAG Case 调用 `RagAnswerService.answerForEvaluation()`，并把检索权限绑定到 Run 创建用户。
8. Harness Case 会等待有限时间内的异步子 Agent，并把父子 Trace 合并到证据中。
9. Workflow Case 保存工作流 Run、节点状态和节点对应的 Agent Run。
10. 执行结果转换为统一 `EvaluationExecutionEvidence`。
11. `EvaluationCheckEvaluator` 执行确定性规则。
12. 如果 Run 配置了判官模型，`EvaluationJudgeService` 对 `LLM_RUBRIC` 做影子判断。
13. Result 写入 `md_eval_result`，Run 的通过数、失败数和状态同步更新。
14. 全部 Case 结束后 Run 进入 `SUCCEEDED`；执行异常进入 `FAILED`。

#### 证据来源

评测不是只比较最终文本，而是统一收集：

- 最终答案。
- Trace Run ID。
- 工具名称、调用顺序、输入、输出、耗时和状态。
- Skill 加载记录，从 Skill 工具调用参数中提取。
- 子 Agent 名称、同步/异步模式、完成状态、父子 Run。
- RAG Query ID、召回文档、Chunk、标题、分数和来源地址。
- 检索耗时、生成耗时、总耗时和输入/输出 Token。

这道设计可以回答“如何评测 Agent 过程，而不是只评测最终答案”的面试题。

#### 确定性检查与 LLM Judge

确定性检查当前覆盖：

- 执行成功、答案包含/禁止包含。
- 工具必须调用、禁止调用和调用顺序。
- Skill 必须加载或禁止加载。
- 子 Agent 必须/禁止调用、顺序、数量、完成状态和同步/异步模式。
- 最大工具步骤和最大耗时。
- RAG 资料必须/禁止召回、引用编号有效和资料不足时拒答。

核心取舍是：

- 最终通过率只由确定性检查决定，便于解释和自动回归。
- `LLM_RUBRIC` 只对显式配置的 Case 执行，结果以 `shadow=true` 单独保存。
- 判官尚未人工校准时，不直接阻断发布。
- 未显式配置检查规则时，默认使用 `EXECUTION_SUCCESS`。
- 当前任一确定性规则失败都会使 Case 失败；`veto` 字段已保留，但尚未实现“非否决规则失败仍通过”的语义。

#### 聚合与对比

`EvaluationRunService` 负责：

- 总通过率按 Case 去重计算。
- 多维度 Case 在每个已选维度中各计一次，但维度内部仍按 Case 去重。
- 汇总平均耗时、P95、输入 Token 和输出 Token。
- 将候选 Run 与基线 Run 按整体、维度和性能指标比较。
- 打开 Result 对应的 Trace 或 RAG Query，形成“指标 → 失败 Case → 执行证据”的诊断路径。

#### 前端实现

- `/evaluations` 页面同时承载 Case 和 Run 两个工作区。
- `api/evaluation.ts` 封装 Case CRUD、批量导入、Run 创建、详情、取消和对比。
- `features/evaluation/schema.ts` 维护“维度 → 允许目标 → 允许检查类型 → 检查参数字段”的矩阵。
- 页面按选择结果动态生成表单，最终组装 `target / expected / checks`，避免用户直接编辑原始 JSON。
- 结果页可查看检查明细、判官结果、Token、耗时，并跳转到 Trace。

#### 当前边界

- Run 内 Case 串行执行。
- 取消是协作式的，主要在 Case 之间检查；不承诺立即中断正在执行的 Case。
- 评测触发 HITL 人工确认时，首版直接失败，不自动替用户审批。
- 独立 `MODEL` 执行器尚未开放。
- RAG Agent 当前是“一次平台检索 + Agent 生成”，不是自主多轮 Agentic RAG。
- LLM Judge 是影子结果，不进入本轮通过率。
- 单次成本尚未基于模型价格表计算。

## 7. 常见 AI Agent 面试题覆盖

### 7.1 Agent 基础

- Agent 与固定 Workflow 的区别。
- ReAct、Plan-and-Execute 和 Reflection 的差异。
- 如何控制循环次数、Token 成本和工具调用次数。
- 如何设计短期记忆、长期记忆和会话状态。
- 如何评估 Agent 是否真的优于普通 Workflow。

### 7.2 Runtime 与可靠性

- Run 状态机如何设计。
- 分布式锁、租约和幂等的职责边界。
- 工具超时、重复执行和副作用如何处理。
- SSE 断连、服务重启和任务取消如何恢复。
- HITL 与异步执行如何结合。

### 7.3 工具与沙箱

- 工具执行为什么要隔离。
- Sandbox 如何动态创建和回收。
- 用户代码如何访问指定 Workspace。
- 如何限制 CPU、内存、执行时间和网络。
- 如何防止工具越权、命令注入和数据外泄。

### 7.4 RAG

- Chunk 策略、Embedding、向量索引和召回。
- 向量检索、关键词检索和混合检索。
- Rerank 的作用和位置。
- 无召回、错误召回和模型幻觉如何处理。
- RAG 的离线评测和线上指标。

### 7.5 Agent 质量评测

- Case、Run、Result 为什么拆成三层？
- 为什么评测 Agent 要复用真实执行链路，而不是直接调用模型？
- 如何评测工具选择、工具顺序、Skill 加载和子 Agent 编排？
- 为什么每个 Case 要使用独立会话，并把 Trace 来源标记为 `evaluation`？
- 为什么确定性规则决定通过率，LLM Judge 只做影子结果？
- 如何避免评测放大模型和工具成本？
- 如何保证不同时间的评测结果可比较？
- 取消正在运行的评测时，如何定义一致性？
- 如何评测 RAG 的召回、引用和“不知道”能力？
- 如何从通过率下降定位到具体 Agent、Prompt 或工具版本？

### 7.6 可观测性与成本

- 如何定义 Agent Trace 层级。
- 如何统计首 Token 延迟、总耗时和工具耗时。
- 如何统计 Token 和模型成本。
- 如何定位一次失败请求的具体阶段。

### 7.7 安全与系统设计

- Prompt Injection 的防护边界。
- 模型参数和数据库凭据如何隔离。
- 单节点演示架构如何演进为多租户和高并发架构。
- 如何设计配额、限流、排队和优先级。
- 当前最可能成为瓶颈的组件是什么。

## 8. 面试回答结构

每个功能都按以下七步表达：

1. **业务问题**：为什么需要这个能力。
2. **总体方案**：一句话说明架构选择。
3. **调用链**：从入口讲到最终结果。
4. **数据与状态**：关键数据存在哪里，状态如何变化。
5. **可靠性**：超时、重试、幂等、取消和恢复。
6. **安全与可观测性**：权限、隔离、Trace 和指标。
7. **取舍与演进**：当前边界及流量增长后的改造方向。

一个合格的回答应同时包含：

- 一条主线。
- 两个关键取舍。
- 三个故障场景。
- 一组观测指标。
- 一个可演进方向。

## 9. 主动回忆训练

每完成一个主题，按以下顺序训练：

1. 关闭文档，在白纸上画调用链。
2. 用 2 分钟口述，不看代码和笔记。
3. 回答三个“为什么这样设计”。
4. 回答三个“这里出故障怎么办”。
5. 回看代码，只修正遗漏和错误。
6. 将遗漏点写成问答，第二天再次回忆。

不要以“看过代码”为完成标准。完成标准是能够脱稿重建链路。

## 10. 模拟面试验收

### 10.1 第一轮：项目介绍

- 90 秒介绍项目背景、核心模块和主要职责。
- 5 分钟讲清一个最有代表性的 Agent 执行链路。
- 3 分钟解释 Sandbox、TOS、MySQL 锁和 StateStore 的作用。

### 10.2 第二轮：故障追问

至少覆盖：

- Sandbox 创建失败。
- Sandbox Pod 中途退出。
- 工具执行超时。
- 模型返回格式错误。
- 重复提交产生两个 Run。
- 服务重启时仍有运行中的任务。
- SSE 连接中断。
- RAG 没有召回正确文档。
- 评测目标与维度不匹配。
- 评测执行超时或触发人工确认。
- LLM Judge 输出非法 JSON。
- 用户尝试访问其他工作区。

### 10.3 第三轮：系统设计

- 如何从单节点演示环境演进到多租户。
- 如何支持高并发 Sandbox 调度。
- 如何控制模型成本。
- 如何把串行评测演进成受控并发评测。
- 如何设计限流、队列和优先级。
- 如何保证快照一致性和任务幂等。

## 11. 完成标准

满足以下条件后进入正式面试：

- 能脱稿画出系统架构图和五张核心时序图。
- 能为每个 P0 功能连续回答至少三个“为什么”。
- 能为每个 P0 功能连续回答至少三个故障场景。
- 能明确区分已实现、部分实现、未实现和设计规划。
- 能解释当前方案的成本、局限和流量扩大后的演进路径。
- 30 道高频题中至少 24 道可以脱稿回答。

## 12. 两天压缩方案

| 时间 | 内容 | 产出 |
| --- | --- | --- |
| 第 1 天上午 | 系统架构、Agent 主链路、Runtime | 架构图和 Agent 功能卡 |
| 第 1 天下午 | Sandbox、Workspace、TOS、状态机、HITL | 生命周期图和可靠性问答 |
| 第 2 天上午 | RAG、Trace、评测、安全 | RAG 与 Trace 链路图 |
| 第 2 天下午 | 高频题、故障题、模拟面试 | 30 道问答和薄弱点清单 |

压缩方案需要减少配置和边角模块，但 P0 主链路不能省略。

## 13. 相关文档

- [Agent Platform 文档入口](README.md)
- [平台架构](../architecture/platform.md)
- [上下文管理](../architecture/context-management.md)
- [上下文、状态与 Workspace](../architecture/context-state-and-workspace.md)
- [Agent 生产可用性评估](agent-production-readiness.md)
- [RAG 模块](rag-module.md)
- [评测模块](evaluation-module.md)
- [Agent 时间线](TIMELINE.md)

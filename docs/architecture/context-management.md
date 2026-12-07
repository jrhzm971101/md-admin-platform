# 上下文管理机制与原理

> 目标：快速理解并记住 Agent 平台上下文管理如何配置、如何生效、如何观测。  
> 定位：机制总览；具体操作见[上下文管理验收用例](../changelog/agent/2026-12-05_context-management-acceptance-cases.md)。
>
> 状态持久化与工作区存储见[上下文状态与工作区存储机制速览](context-state-and-workspace.md)。

## 1. 一句话理解

**REACT 用平台轻量守卫保证上下文不爆炸；HARNESS 继续使用官方压缩、记忆和结果驱逐体系。所有配置先经过统一策略解析，再由 Builder 装配，并在调用链中留下可验证指标。**

记忆口诀：

```text
REACT：只守不记
HARNESS：官方收敛
配置：DB -> Definition -> EffectivePolicy -> Builder
观测：每次推理都能看到预算、前后 Token 和裁剪结果
```

## 2. 总体链路

```text
md_agent_runtime / md_agent_memory
            ↓
AgentDefinitionResolver
实体行 -> AgentDefinition
            ↓
ContextPolicyResolver
分散字段 -> EffectiveContextPolicy
            ↓
ConfigurableAgentBuilder
                ├─ REACT  -> ReactContextGuardMiddleware
                └─ HARNESS -> Compaction / Memory / Eviction
            ↓
一次推理的实际上下文
            ↓
ContextTelemetry + AgentRunTraceMiddleware
            ↓
执行链路页面上的上下文指标
```

关键原则：**Resolver 决定“最终是什么”，Builder 只负责“怎么装配”。**

## 3. 两条运行链路

### 3.1 REACT：只保证有界，不沉淀记忆

REACT 不使用 HARNESS 的长期记忆体系，只挂载平台自己的轻量中间件。

```text
推理前
  -> 估算上下文 Token
  -> 未超预算：直接调用模型
  -> 超预算：
       1. 裁剪较早的大工具结果
       2. 保留最近消息，并从 USER 边界开始
       3. 从最旧完整轮次开始删除
       4. 截断单条超长文本
       5. 仍超限：返回 CONTEXT_OVERFLOW
  -> 模型仍报 overflow：
       紧急裁剪
       -> 只重试一次
```

REACT 不做：

- 摘要压缩；
- 长期记忆；
- `MEMORY.md`；
- workspace 注入；
- 工具结果落盘；
- memory tools。

被删除的旧上下文不会自动恢复。这是有界上下文的代价。

### 3.2 HARNESS：继续使用官方上下文体系

HARNESS 使用框架的：

- 自动压缩；
- 工具结果驱逐；
- 长期记忆 Flush/Consolidation；
- session/workspace 上下文。

平台只负责把数据库中的配置翻译成官方 Builder 参数。

## 4. 上下文模式

### REACT

| 模式 | 行为 |
| --- | --- |
| `OFF` | 不挂平台守卫 |
| `DEFAULT` | 挂守卫，使用平台默认预算和裁剪参数 |
| `CUSTOM` | 挂守卫，使用显式上下文预算等配置 |

### HARNESS

| 模式 | 行为 |
| --- | --- |
| `DEFAULT` | 使用官方默认压缩/驱逐；记忆默认 10 分钟节流 Flush |
| `CUSTOM` | 使用显式压缩、记忆、Flush 配置 |
| `OFF` | 不允许保存；旧快照装配时安全回落为 `DEFAULT` |

为什么 HARNESS 不允许完全关闭：

> HARNESS 是长会话编排体，关闭上下文安全后更容易直接发生 context overflow。OFF 不是“省配置”，而是安全风险。

## 5. 配置模型

### 5.1 通用配置

存放在 `md_agent_runtime`：

| 字段 | 作用 |
| --- | --- |
| `context_policy_mode` | `OFF / DEFAULT / CUSTOM` |
| `max_context_tokens` | 显式上下文预算 |
| `auxiliary_model_ref` | 压缩、记忆等辅助模型的统一回退 |

### 5.2 HARNESS 记忆配置

存放在 `md_agent_memory`：

| 字段 | 作用 |
| --- | --- |
| `memory_flush_mode` | `ALWAYS / THROTTLED / COMPACTION_ONLY` |
| `memory_flush_interval_ms` | THROTTLED 间隔，空值默认 10 分钟 |
| 高级压缩字段 | trigger、keep、summary、truncate、prune |
| 高级记忆字段 | flush prompt、consolidation、retention |
| 驱逐字段 | 单结果最大字符、预览、落盘路径、豁免工具 |

### 5.3 为什么拆表

REACT 不允许有 `md_agent_memory` 行。

如果把通用上下文策略放进 memory 表，REACT 为了配置预算就必须写一条会被校验拒绝的记忆行。因此：

- 两类 Agent 都有的策略放 Runtime；
- 只有 HARNESS 才有的记忆 Flush 放 Memory。

## 6. 最终策略优先级

### 6.1 上下文预算

```text
显式 max_context_tokens > 0
  -> 使用显式值
否则
  -> 模型窗口的 80%
  -> 模型窗口未知时使用 80K
```

非正预算属于非法新配置；历史脏数据装配时按未配置处理。

### 6.2 压缩 / 记忆模型

```text
功能专属模型
  -> auxiliaryModelRef
  -> 主模型
```

例如记忆模型：

```text
memoryModelRef 非空 -> 使用 memoryModelRef
否则 auxiliaryModelRef 非空 -> 使用 auxiliaryModelRef
否则 -> 主模型
```

压缩模型同理，只是专属字段叫 `compactionModelRef`。

### 6.3 Flush 优先级

```text
旧版显式 flushTrigger
  > memoryFlushMode 简化配置
  > HARNESS DEFAULT 的 10 分钟节流
  > 框架默认
```

简化模式映射：

| 简化模式 | 框架语义 |
| --- | --- |
| `ALWAYS` | 每次调用后主动 Flush |
| `THROTTLED` | 按最小间隔 Flush |
| `COMPACTION_ONLY` | 日常不主动 Flush，压缩前由 `flushBeforeCompact` 决定 |

旧版 `flushTrigger` 仍然优先，保证存量 Agent 行为不被新配置覆盖。

## 7. EffectiveContextPolicy

`ContextPolicyResolver` 输出一份不可变策略：

| 输出 | 含义 |
| --- | --- |
| `contextPolicyMode` | 最终有效模式 |
| `reactGuardEnabled` | 是否挂 REACT 守卫 |
| `maxContextTokens` | 有效预算 |
| `compactionDisabled` | 是否关闭压缩 |
| `compactionConfigured` | 是否生成压缩配置 |
| `memoryConfigured` | 是否生成记忆配置 |
| `memoryFlush` | 最终 Flush 模式与间隔 |
| `evictionDisabled` | 是否关闭工具结果驱逐 |
| `evictionConfigured` | 是否生成驱逐配置 |
| `compactionModelRef` | 最终压缩模型 |
| `memoryModelRef` | 最终记忆模型 |

Builder 不再重复判断字段优先级。

## 8. REACT 默认裁剪参数

| 参数 | 默认值 |
| --- | ---: |
| 模型窗口使用比例 | 80% |
| 模型窗口未知时预算 | 80K Token |
| 单条旧工具结果最大字符 | 20K |
| 工具结果首尾预览 | 各 1K |
| 保留最近消息 | 10 条 |
| 最近完整工具结果 | 3 条 |
| Overflow 紧急保留消息 | 4 条 |
| Overflow 工具结果预览 | 各 200 字符 |
| Overflow 重试 | 1 次 |

必记排序：**旧工具结果 → 旧轮次 → 超长文本 → overflow 重试。**

## 9. Tool 配对不变量

裁剪时不能留下孤立的工具结果。

```text
ASSISTANT tool_use
TOOL tool_result
```

这两条必须一起保留或一起删除。保留窗口必须从 USER 边界开始，不能从 TOOL 消息开始。

## 10. 状态同步

REACT 裁剪后同时更新：

1. 本轮 `ReasoningInput.messages()`；
2. 持久化 `AgentState.contextMutable()`。

如果只改本次输入，下一轮旧上下文又会回来；如果只改 state，本轮模型仍然会收到超限上下文。

## 11. Overflow 处理

两种 overflow：

1. 本地估算已超预算：执行常规裁剪；
2. 模型仍返回 context overflow：执行紧急裁剪并重试一次。

紧急裁剪会：

- 只保留极少量最近消息；
- 工具结果缩成短预览；
- 更新 state；
- 只重试一次，避免无限循环。

仍失败则 run 以 `CONTEXT_OVERFLOW` 结束。

## 12. HARNESS Memory Flush

| 模式 | 日常调用结束 | 压缩前 |
| --- | --- | --- |
| `ALWAYS` | Flush | 看 `flushBeforeCompact` |
| `THROTTLED` | 距上次 Flush 超过间隔才 Flush | 看 `flushBeforeCompact` |
| `COMPACTION_ONLY` | 不主动 Flush | 看 `flushBeforeCompact` |

默认 `THROTTLED=10 分钟` 的作用是减少每次调用都触发一次记忆整理的成本。

## 13. 配置页面原则

页面只保留业务语义配置：

- 上下文保护模式；
- 最大上下文 Token；
- 辅助模型；
- 压缩开关；
- 记忆 Flush 模式；
- 工具结果驱逐开关。

少见底层结构收进高级表单：

- 参数裁剪；
- Prune；
- Skill 管理配置；
- 旧版 Flush 覆盖提示。

不再展示：

- `generate-options`；
- `model-execution-config`；
- `tool-execution-config`；
- `retrieve-config`；
- `filesystem` JSON；
- reasoning-effort、RAG mode、长期记忆模式等未接线字段。

## 14. 调用链观测

每次推理节点记录：

| 指标 | REACT | HARNESS |
| --- | --- | --- |
| 上下文来源 | 守卫精确值 | Token 估算 |
| 策略模式 | 有 | 有 |
| 预算 | 有 | 配置时有 |
| 调用前 Token | 有 | 有 |
| 调用后 Token | 有 | 有 |
| 工具结果裁剪数 | 有 | 可能没有 |
| 删除消息数 | 有 | 可能没有 |
| 文本截断 | 有 | 可能没有 |
| Overflow 重试 | 有 | 可能没有 |
| Flush 模式/间隔 | 通常没有 | 有 |

上下文指标在业务 trace 的 `Payload.metrics` 中，不新增事件类型和数据库表。

## 15. 日志与 requestId

requestId 用于把一次上下文异常串起来：

```text
Nginx access log
  -> Gateway
  -> Agent
  -> Reactor 异步线程
  -> AgentExecutor 线程
```

响应头只返回一个 `X-Request-ID`。遇到 context overflow 时，应能用 requestId 找到同一请求的跨服务日志。

## 16. 异常和终态

上下文相关常见结果：

| 结果 | 含义 |
| --- | --- |
| 正常完成 | 上下文未超限，或裁剪后成功 |
| `CONTEXT_OVERFLOW` | 裁剪与紧急重试后仍超限 |
| `USER_CANCELLED` | 用户主动停止 |
| 模型超时 | 模型调用阶段超时 |
| 上游限流 | provider 返回 429/rate limit |
| 配额不足 | provider 返回 quota/budget |

页面必须区分“运行中”和“已失败”，不能出现永久转圈。

## 17. 历史事实不重写

配置改变只影响后续新 run。

```text
run 1：DEFAULT / 80K
修改配置为 CUSTOM / 100
run 2：CUSTOM / 100
```

重新打开 run 1 时，仍应显示 `DEFAULT / 80K`。历史 run 记录的是“当时实际使用的策略”，不是当前配置。

## 18. 代码地图

| 层 | 关键类 |
| --- | --- |
| 存储模型 | `AgentRuntimeEntity`、`AgentMemoryEntity` |
| 装配输入 | `AgentDefinition` |
| 行束解析 | `AgentDefinitionResolver` |
| 最终策略 | `ContextPolicyResolver` |
| REACT 守卫 | `ReactContextGuardMiddleware` |
| HARNESS 装配 | `ConfigurableAgentBuilder` |
| 指标交接 | `ContextTelemetry` |
| 调用链 | `AgentRunTraceMiddleware`、`AgentRunEventTranslator` |

## 19. 最重要的不变量

1. REACT 只做硬上界，不生成摘要、不沉淀记忆。
2. HARNESS 不允许关闭上下文保护。
3. Resolver 是默认值和优先级的唯一出口。
4. 显式高级配置优先于简化配置。
5. 功能专属模型优先于辅助模型。
6. 裁剪后本次输入与持久化 state 必须同时更新。
7. 工具调用和工具结果不能拆开。
8. 最新 USER 消息必须保留。
9. 历史 run 的策略和指标不能被新配置重写。
10. 所有异常最终都必须进入明确终态。

## 20. 快速回忆版

```text
REACT：
  预算 = 显式 > 80%窗口 > 80K
  超限 = 旧工具结果 -> 旧轮次 -> 截断 -> overflow 重试一次
  只保留有界上下文，不做长期记忆

HARNESS：
  官方压缩 + 记忆 + 驱逐
  DEFAULT 记忆 10 分钟节流
  CUSTOM 使用显式配置
  OFF 不安全，禁止

配置优先级：
  模型：专属 > 辅助 > 主模型
  Flush：旧 flushTrigger > 简化模式 > 默认

观测：
  每次推理显示策略、预算、前后 Token、裁剪、Flush
  requestId 串联页面、日志和指标

核心不变量：
  本次输入与 state 同步、工具调用成对、最新问题保留、历史事实不改写
```

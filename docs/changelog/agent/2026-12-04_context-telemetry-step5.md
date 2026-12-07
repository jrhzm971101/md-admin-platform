# 上下文管理 Step 5：轻量观测与长会话验收

> 日期：2026-12-04
> 前置：REACT 守卫、简化配置、统一策略、HARNESS 安全默认值
> 目标：能够从现有调用链看到上下文预算、裁剪和 overflow 重试，同时不新增存储表。

## 1. 设计选择

复用调用链现有 Reasoning 节点，把上下文指标放进 `Payload.metrics`：

- 不新增事件类型；
- 不修改 `md_agent_run_event` 表结构；
- 不改变 SSE 协议；
- 前端复用现有链路详情字段展示。

上下文守卫通过 `RuntimeContext` 把本次推理的观测结果交给
`AgentRunTraceMiddleware`。指标按 Agent 名分桶，不写入中间件实例字段，避免父子 Agent
并发时串数据。

## 2. REACT 精确指标

REACT 守卫在每次推理前上报：

| 指标 | 含义 |
| --- | --- |
| `contextSource=react_guard` | 数据来自实际守卫执行 |
| `contextPolicyMode` | `OFF / DEFAULT / CUSTOM` |
| `contextBudgetTokens` | 本次计算的硬预算 |
| `contextTokensBefore` | 裁剪前估算 Token |
| `contextTokensAfter` | 裁剪后估算 Token |
| `contextToolResultsPruned` | 被预览替换的工具结果数 |
| `contextMessagesDropped` | 删除的旧消息数 |
| `contextTruncated` | 是否发生文本截断 |
| `contextOverflowRetried` | 是否因模型 overflow 紧急重试 |

即使没有发生裁剪，也会记录预算和前后 Token，便于判断距离上限还有多少空间。

## 3. HARNESS 指标

当前框架没有提供稳定的压缩/Flush 完成事件，因此不伪造结果：

- `contextSource=estimate` 表示 Token 来自本次推理输入估算；
- 记录 `contextPolicyMode`；
- 显式预算存在时记录 `contextBudgetTokens`；
- 记录装配后的 `contextMemoryFlushMode` 和 `contextMemoryFlushIntervalMs`。

这能回答“当前策略是什么、这轮上下文多大”，但暂不声称“本轮实际压缩了几次”。
如果框架后续提供压缩与 Flush 事件，可继续通过同一 metrics 入口补充。

## 4. 前端展示

调用链详情继续使用现有指标区域，增加中文标签：

- 上下文观测；
- 上下文策略；
- 上下文预算；
- 调用前 / 调用后 Token；
- 裁剪工具结果；
- 删除消息；
- 文本截断；
- Overflow 重试；
- 记忆 Flush 策略与间隔。

没有新增页面，也不会让普通用户先看到底层 JSON。

## 5. 长会话测试

`ReactContextGuardMiddlewareTest` 新增 200 轮对话用例：

- 每轮包含 USER / ASSISTANT 长文本；
- 裁剪后 Token 不超过硬预算；
- 会删除旧消息；
- 最新 USER 问题必须保留。

现有测试继续覆盖工具结果优先裁剪、TOOL 配对保护、状态与本次输入同步、
overflow 只重试一次。

## 6. 验证

- 后端模块编译通过；
- React 守卫、Trace Middleware、事件翻译和策略解析测试通过；
- 前端 Trace adapter 与后端契约测试通过；
- 前端整体类型检查与路由冒烟通过。

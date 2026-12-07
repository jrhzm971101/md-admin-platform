# 普通 REACT 上下文守卫

> 日期：2026-12-04
> 目标：普通 REACT 长会话不出现上下文爆炸
> 边界：不生成摘要、不沉淀长期记忆、不写 workspace、不注册 memory tools

## 1. 默认策略

`ReactContextGuardMiddleware` 在每次 REACT 推理前检查最终消息列表。

| 配置 | 默认值 |
| --- | --- |
| 模型窗口使用比例 | 80% |
| 模型窗口未知时预算 | 80K tokens |
| 单条旧工具结果最大字符 | 20K |
| 工具结果首尾预览 | 各 1K 字符 |
| 保留最近消息 | 10 条 |
| 最近完整工具结果 | 3 条 |
| overflow 紧急保留消息 | 4 条 |
| overflow 工具结果预览 | 各 200 字符 |
| overflow 重试 | 1 次 |

单 Agent 可通过 `md_agent_runtime.max_context_tokens` 覆盖预算。

## 2. 裁剪顺序

```text
估算总 token
  -> 未超预算：直接进入模型
  -> 超预算：
       1. 裁剪较早的大工具结果
       2. 保留最近消息并调整到 USER 边界
       3. 从最旧完整轮次开始删除
       4. 截断单条超长文本
       5. 仍超预算：返回 CONTEXT_OVERFLOW
  -> 模型仍报 context overflow：
       1. 保留最近 4 条消息
       2. 工具结果只保留各 200 字符
       3. 重试模型一次
```

任何裁剪都会同时更新：

- `AgentState.contextMutable()`；
- 当前 `ReasoningInput.messages()`。

## 3. Tool 配对保护

保留窗口必须从 USER 边界开始，不能从 TOOL 消息开始。删除旧轮次时也以 USER 为边界，避免拆开：

```text
ASSISTANT tool_use
TOOL tool_result
```

## 4. 接入位置

`ConfigurableAgentBuilder.buildReact()` 在装配 REACT 时添加：

```java
builder.middleware(new ReactContextGuardMiddleware(model, def.getMaxContextTokens()));
```

中间件 `order=0`，位于用户 middleware 之后、REACT 核心推理之前。

## 5. 不做的能力

- 不调用摘要模型；
- 不写 `MEMORY.md`；
- 不写 session JSONL；
- 不做 tool result 落盘；
- 不做 workspace 记忆注入；
- 不注册 `memory_search` / `memory_get`；
- 不复制 Harness `CompactionMiddleware`。

因此，被裁剪的旧消息不会自动恢复。这是为了用最低复杂度保证上下文有界。

## 6. 验证

`ReactContextGuardMiddlewareTest` 覆盖：

- 大工具结果先被裁剪；
- 保留窗口不从 TOOL 开始；
- 最新 USER 消息保留；
- state 与本次 ReasoningInput 同步更新；
- 模型 context overflow 只重试一次；
- 紧急裁剪确实缩短消息内容。

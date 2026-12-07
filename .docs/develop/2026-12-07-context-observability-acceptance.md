# 上下文管理与可观测联合验收方案

> 日期：2026-12-07  
> 范围：REACT / HARNESS 上下文管理、调用链观测、长会话验证  
> 关联：[上下文管理验收用例](../../agent-platform/docs/develop/2026-12-05_context-management-acceptance-cases.md)、[上下文观测 Step 5](../../agent-platform/docs/develop/2026-12-04_context-telemetry-step5.md)、[OBS-03～06](2026-12-06-observability-obs03-06.md)

## 1. 联合验收目标

上下文管理和可观测是一条能力链：

```text
配置上下文策略
  -> 触发一次真实对话
  -> 调用链展示预算、裁剪和溢出结果
  -> 对照页面数据验证策略确实生效
```

验收时不只看“页面能保存配置”，还必须同时证明：

1. 配置被正确装配；
2. 本次调用使用了该配置；
3. 调用链能看到上下文变化；
4. 历史 run 保留当时的观测事实；
5. 异常时能通过状态、错误码和 requestId 定位。

## 2. 验收数据

准备以下 Agent：

| 数据 | 用途 |
| --- | --- |
| `REACT_DEFAULT` | REACT `DEFAULT` 策略 |
| `REACT_CUSTOM` | REACT 低预算 `CUSTOM` 策略 |
| `HARNESS_DEFAULT` | HARNESS 默认策略 |
| `HARNESS_NO_MEMORY` | 无 Memory 行的 HARNESS，验证默认配置入口 |

页面入口：

- 统一门户：<http://localhost:5274/>
- Agent 平台：`/agent/`
- 生产门户：<http://106.53.145.158:30981/>

环境限制：

- REACT 的上下文裁剪指标是精确值。
- HARNESS 当前记录的是输入 Token 估算和配置策略，不是框架内部压缩次数。
- 上下文指标在业务 trace 中展示，不要求进入 Prometheus；Prometheus 当前主要承担线程池、trace 归档等运行指标。

## 3. 能力对应关系

| 上下文能力 | 可观测证据 | 页面位置 |
| --- | --- | --- |
| 策略模式 | `contextPolicyMode` | 链路详情指标 |
| 上下文预算 | `contextBudgetTokens` | 链路详情指标 |
| 裁剪前 Token | `contextTokensBefore` | 链路详情指标 |
| 裁剪后 Token | `contextTokensAfter` | 链路详情指标 |
| 工具结果裁剪 | `contextToolResultsPruned` | 链路详情指标 |
| 消息删除 | `contextMessagesDropped` | 链路详情指标 |
| 文本截断 | `contextTruncated` | 链路详情指标 |
| Overflow 重试 | `contextOverflowRetried` | 链路详情指标 |
| 记忆 Flush | `contextMemoryFlushMode / Interval` | 链路详情指标 |
| 上下文溢出 | `CONTEXT_OVERFLOW` 错误码 | 失败 run 详情 |
| 运行归属 | userId / sessionId | 会话记录、链路根节点 |

## 4. 基础可观测能力

### OBS-01 调用链可打开

1. 发起一次普通对话。
2. 从对话页或执行链路页进入本次 run。
3. 展开推理节点。

通过标准：

- runId 可从页面看到；
- 根节点显示 Agent、会话、用户、耗时和 Token；
- 推理、工具、子 Agent 节点能形成正确的树；
- 指标区域能展开查看。

### OBS-02 requestId 关联

1. 在浏览器开发者工具中发起一次对话。
2. 记录响应头 `X-Request-ID`。
3. 使用同一个 requestId 查询 Nginx、Gateway、Agent 日志。

通过标准：

- 响应头只有一个 `X-Request-ID`；
- Nginx access log、Gateway 日志、Agent 日志的 requestId 一致；
- Reactor 与 AgentExecutor 异步线程日志仍保留 requestId。

上下文相关异常发生时，requestId 是定位日志的第一入口。

## 5. REACT 联合验收

页面：`Agents → REACT_DEFAULT → 运行时`。

### CM-R-01 默认策略观测

| 步骤 | 操作 | 预期 |
| --- | --- | --- |
| 1 | 查看上下文保护模式 | 有 `OFF / DEFAULT / CUSTOM` |
| 2 | 保持 `DEFAULT`，保存并发布 | 配置持久化 |
| 3 | 发起普通对话 | 新 run 可打开 |
| 4 | 查看推理节点指标 | `上下文观测 = REACT 守卫（精确）` |
| 5 | 检查策略、预算、前后 Token | 字段有值，且与本次 run 对应 |

### CM-R-02 低预算 CUSTOM 裁剪

1. 选择 `CUSTOM`。
2. 最大上下文 Token 设置为 `100`。
3. 保存、发布并重新加载。
4. 发送一段长文本。
5. 打开新 run 的推理节点。

通过标准：

- `contextPolicyMode=CUSTOM`；
- `contextBudgetTokens=100`；
- 调用前 Token 明显大于调用后；
- 出现 `contextMessagesDropped > 0`、工具结果裁剪或文本截断；
- 最新用户问题仍保留；
- 不出现上下文溢出错误。

### CM-R-03 OFF 行为

1. 选择 `OFF`，保存发布。
2. 发起对话。
3. 查看链路指标。

通过标准：

- REACT 不挂载平台上下文守卫；
- 页面仍可正常对话；
- 链路中不出现守卫精确裁剪指标；
- 可以保留 Token 估算，但不能伪装成守卫已执行。

### CM-R-04 Overflow 兜底

准备一个极低预算或超长输入场景，使模型返回 overflow。

通过标准：

- 优先发生一次紧急裁剪后重试；
- `contextOverflowRetried=true`；
- 只重试一次；
- 仍失败时 run 终态为上下文溢出；
- 错误码可定位为 `CONTEXT_OVERFLOW`；
- 页面不能一直停在运行中。

## 6. HARNESS 联合验收

页面：`Harness 工作台 → HARNESS_DEFAULT → 运行时 / 上下文与记忆`。

### CM-H-01 默认策略

| 步骤 | 操作 | 预期 |
| --- | --- | --- |
| 1 | 查看上下文策略 | 只有 `DEFAULT / CUSTOM`，不能选择 OFF |
| 2 | 保持 DEFAULT 保存发布 | 保存成功 |
| 3 | 发起对话 | 新 run 可打开 |
| 4 | 查看推理指标 | `上下文观测 = Token 估算` |
| 5 | 检查 Flush 策略 | 默认显示 `THROTTLED`、10 分钟 |

### CM-H-02 ALWAYS Flush

1. 将记忆模式设为 `ALWAYS`。
2. 保存发布并刷新。
3. 产生一次对话。
4. 查看推理指标。

通过标准：

- 配置仍为 `ALWAYS`；
- 链路中 `contextMemoryFlushMode=ALWAYS`；
- 节流间隔为空；
- run 正常结束。

### CM-H-03 THROTTLED Flush

1. 设置 `THROTTLED`，间隔为 `120000` 毫秒。
2. 保存发布。
3. 进行多轮对话。

通过标准：

- 链路显示 `THROTTLED`；
- 链路显示间隔 `120000`；
- 配置不会在后续轮次变成默认值；
- 会话记录能看到完整会话。

### CM-H-04 COMPACTION_ONLY

1. 设置 `COMPACTION_ONLY`。
2. 保存发布。
3. 产生多轮对话。

通过标准：

- 链路显示 `NEVER` 或对应的“仅压缩前”语义；
- 节流间隔为空；
- 压缩前 Flush 仍由 `flushBeforeCompact` 控制。

### CM-H-05 无 Memory 行

1. 打开 `HARNESS_NO_MEMORY → 上下文与记忆`。
2. 点击“启用默认配置”。
3. 保存并刷新。
4. 发起对话。

通过标准：

- 初始显示启用入口，不是空白页；
- 保存后 Memory 行存在；
- 默认 Flush 为 `THROTTLED`；
- 新 run 的链路显示 HARNESS 策略与上下文估算。

## 7. 配置简化联合验收

进入 HARNESS 的“上下文与记忆”页。

| 检查项 | 预期 |
| --- | --- |
| 原始 JSON 编辑框 | 页面中不存在 |
| “高级上下文规则”按钮 | 打开结构化表单 |
| 触发行数、Token、参数截断 | 表单可见 |
| Prune 保护、最小删除、输出上限 | 表单可见 |
| 豁免工具 | 支持多选和回车添加 |
| 技能管理高级配置 | 独立表单，不暴露原始 JSON |
| 旧版 `flush_trigger` | 只显示覆盖提示和清除按钮 |
| 无效底层字段 | `generate-options`、`RAG 模式`、`filesystem（JSON）` 不出现 |

保存高级表单后刷新页面，确认“已配置 N 组高级规则”仍然存在。

## 8. 长会话联合验收

### CM-L-01 REACT 连续长会话

1. 使用 REACT_CUSTOM 低预算配置。
2. 连续进行 20～30 轮长对话。
3. 每 5 轮打开一次最新 run。

通过标准：

- 每轮调用后 Token 始终在上界附近；
- 最新问题不丢；
- 历史轮次逐步被删除；
- 出现裁剪时指标可见；
- 页面不出现持续 context overflow。

### CM-L-02 HARNESS 多轮

1. HARNESS 使用默认压缩和记忆配置。
2. 进行多轮对话。
3. 对比前几轮和最后几轮的链路。

通过标准：

- 上下文 Token 不持续无界增长；
- 每轮 run 可回放；
- 策略和 Flush 配置始终可读；
- 会话和 run 能通过 sessionId 关联。

## 9. 异常与可定位性

| 场景 | 页面证据 | 日志证据 |
| --- | --- | --- |
| 上下文溢出 | 失败状态、`CONTEXT_OVERFLOW` | 同 requestId 下的 overflow 日志 |
| 用户取消 | 已取消、`USER_CANCELLED` | 取消请求与 owner 中断 |
| 模型超时 | 超时终态、对应错误码 | 模型调用阶段错误 |
| 上游限流 | 限流终态、对应错误码 | 429 / rate limit |
| 配额不足 | 配额终态、对应错误码 | quota / budget |

验收要求：

- 页面不能把异常显示成一直运行；
- 错误码和用户可读说明同时存在；
- 从 run 详情能判断是推理、工具还是上下文阶段；
- 可用 requestId 找到同一次请求的跨服务日志。

## 10. 历史事实不被改写

1. 用 `DEFAULT` 运行一次。
2. 修改为 `CUSTOM / 100` 并发布。
3. 再运行一次。
4. 分别打开两条历史 run。

通过标准：

- 第一条仍显示 `DEFAULT` 和旧预算；
- 第二条显示 `CUSTOM` 和 100；
- 修改 Agent 配置不会重新解释历史 run；
- 旧 run 的 token、状态和上下文指标保持不变。

## 11. 联合闭环场景

### LOOP-01 配置调整后验证

1. 从概览发现今日 Token 偏高。
2. 进入执行链路，筛选目标 Agent。
3. 找到 Token 最大的 run。
4. 检查该 run 的上下文预算和裁剪指标。
5. 调低上下文预算或切换辅助模型。
6. 发布并重新运行。
7. 对比新旧 run 的调用前后 Token。

通过标准：

- 能定位到高 Token 的 Agent 和 run；
- 调整前有明确基线；
- 调整后新 run 使用新策略；
- 历史 run 保留旧策略；
- 能从链路指标解释优化效果。

### LOOP-02 裁剪是否安全

1. 使用低预算 REACT。
2. 输入包含多轮历史、大工具结果和最新问题。
3. 查看裁剪后的调用链。

通过标准：

- 优先裁剪旧工具结果；
- 删除旧轮次时从 USER 边界开始；
- 不拆开 `assistant tool_use` 与 `tool result`；
- 最新 USER 消息保留；
- 页面显示裁剪数量，能从 run 中回溯。

## 12. 当前不作为失败项的能力

以下能力属于后续可观测/运营规划，不是本轮上下文管理验收前置条件：

- OTEL 标准 span 导出；
- 跨所有 Agent 的上下文溢出率 SLO 看板；
- HARNESS 内部实际压缩次数指标；
- 用户/Agent token 配额强制执行；
- 金额成本快照和预算告警；
- 全量容灾与备份恢复演练。

## 13. 优先验收的 10 条

1. CM-R-01：REACT DEFAULT 产生精确守卫指标。
2. CM-R-02：低预算触发裁剪和删除消息。
3. CM-R-03：REACT OFF 不显示守卫精确指标。
4. CM-H-01：HARNESS 不出现 OFF。
5. CM-H-02～04：三种 Flush 模式与链路一致。
6. CM-H-05：无 Memory 行可启用默认配置。
7. OBS-02：requestId 可贯通三类日志。
8. 第 10 节：历史 run 不被新配置改写。
9. LOOP-01：从 Token 异常到配置优化闭环。
10. LOOP-02：裁剪不破坏工具调用配对和最新问题。

## 14. 验收记录模板

| 用例 | runId | requestId | 配置 | 调用前 Token | 调用后 Token | 裁剪/重试 | 结果 |
| --- | --- | --- | --- | ---: | ---: | --- | --- |
| CM-R-01 |  |  | DEFAULT |  |  |  | 通过/失败 |
| CM-R-02 |  |  | CUSTOM/100 |  |  |  | 通过/失败 |
| CM-H-03 |  |  | THROTTLED/120000 |  |  |  | 通过/失败 |
| LOOP-01 |  |  | 调整前后对比 |  |  |  | 通过/失败 |

## 15. 通过规则

- 配置保存成功但链路没有对应策略，视为未通过。
- 有链路指标但与本次 run/配置对不上，视为未通过。
- 发生裁剪后丢失最新问题，视为未通过。
- 历史 run 被新配置改写，视为未通过。
- 异常 run 无法通过状态、错误码和 requestId 定位，视为未通过。
- 页面未展示的高阶规划能力不计入本轮缺陷，但必须保留在能力边界中。

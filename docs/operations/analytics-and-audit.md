# 运营统计、配额与审计

> 日期：2026-12-09  
> 入口：`/analytics/model-usage`、`/analytics/tools-resources`、
> `/analytics/quotas`、`/analytics/audit`（前端）；`/api/analytics/**`（后端）

## 1. 设计结论

运营统计和审计共享身份字段，但保存为两类不同事实：

```text
用量事实：一次模型请求、一工具调用、一次 Skill/MCP 使用
审计事实：一次控制面有副作用的操作
```

用量事实用于聚合、曲线、成本和配额；审计事实用于追责和操作复盘。

## 2. 四阶段能力

| 阶段 | 能力 | 主要数据 |
| --- | --- | --- |
| P0 | 模型请求数、输入/输出/缓存 Token、RPM、TPM、趋势 | `md_model_call_fact` |
| P1 | 本地工具、MCP、Skill、子 Agent 的调用量、失败率和耗时 | `md_tool_call_fact` |
| P2 | Agent/Model/Prompt/Skill/MCP/权限/工作区等写操作审计 | `md_audit_log` |
| P3 | RPM/TPM 配额、价格、估算成本、阈值告警 | `md_model_quota` |

## 3. 事实采集点

### 3.1 模型调用

`AgentRunTraceMiddleware#onModelCall` 是唯一能同时拿到真实模型和完整
`ChatUsage` 的位置：

```text
ModelCallInput.model.modelKey/provider/modelName
ModelCallEndEvent.usage
  inputTokens
  cachedTokens
  cacheCreationTokens
  outputTokens
  reasoningTokens
  toolPromptTokens
  totalTokens
```

每条事实在调用发生时冻结 `model_key`、provider、Agent、用户、来源和 runId。
查询历史时不再按当前 `md_agent_runtime.model_ref` 反推，因此换模型不会改写历史用量。

### 3.2 工具与资源

`onActing` 记录每次工具结果：

```text
tool_name
tool_category = LOCAL | MCP | SKILL | SUBAGENT
resource_name = MCP server / target agent
duration_ms
status
```

每次 run 开始时额外记录：

- 绑定的 Skill：`LOADED`
- 绑定的 MCP：`CONNECTED`

因此页面能区分“配置引用”“运行时加载”“实际调用”。

### 3.3 审计

`AuditWebFilter` 记录所有 `/api/**` 有副作用的方法，排除聊天和确认请求；
聊天请求由模型/工具事实覆盖。

审计字段：

```text
requestId / traceId
actor
resourceType / resourceKey
action
method / path
status / httpStatus
durationMs
clientIp
```

请求正文不进入审计表，避免复制消息、凭据和大对象。

## 4. 数据表

### `md_model_call_fact`

一次真实模型请求一行，按时间、模型、厂商、Agent、用户、来源建索引。

### `md_tool_call_fact`

一次工具调用或资源加载一行，按工具、分类、Agent、资源建索引。

### `md_audit_log`

一次控制面写操作一行，按时间、操作人、资源、结果建索引。

### `md_model_quota`

一个模型一行：

```text
quota_group
rpm_limit
tpm_limit
input_price_per_million
output_price_per_million
cached_input_price_per_million
currency
warning_percent
enabled
```

## 5. 指标口径

```text
请求数 = md_model_call_fact 行数
RPM = 最近 60 秒模型请求数
TPM = 最近 60 秒 total_tokens 之和
输入 Token = input_tokens
输出 Token = output_tokens
缓存 Token = cached_tokens
错误率 = status != SUCCESS 的请求数 / 请求总数
```

成本：

```text
(input - cached) × input_price
+ cached × cached_input_price
+ output × output_price
```

价格按“每百万 Token”保存。

## 6. 异步与保留期

事实写入使用独立有界单线程队列：

```text
Agent 线程
  -> 字段快照
  -> 有界队列
  -> 单线程写库
```

队列满或数据库失败只记日志和 Micrometer counter，不阻塞真实 Agent 调用。

默认保留期：

- 模型事实：90 天
- 工具事实：90 天
- 审计：365 天

每天 03:25 清理。

## 7. API

```text
GET /api/analytics/dashboard
GET /api/analytics/audit
PUT /api/analytics/quotas/{modelKey}
```

`dashboard` 一次返回：

- 汇总指标
- 请求/Token 趋势
- 模型排行
- Agent/用户/来源排行
- 工具排行
- Skill/MCP 使用
- 配额与成本

## 8. Prometheus

新增计数器：

```text
agent_model_calls_total
agent_model_tokens_total
agent_tool_calls_total
agent_analytics_facts_dropped_total
```

用于实时告警；产品历史曲线读取 MySQL 事实表。

## 9. 验收

1. 发起一次 Agent 对话，`md_model_call_fact` 出现模型调用。
2. 多轮 ReAct 的一轮 Agent 请求产生多次模型调用事实。
3. 工具调用写入 `md_tool_call_fact`，MCP 工具带 server 名。
4. 绑定 Skill/MCP 的 Agent 每次 run 出现 LOADED/CONNECTED 事实。
5. `模型用量`、`工具与资源`、`配额与成本`、`操作审计` 分别作为独立菜单进入。
6. RPM/TPM 卡显示最近一分钟值。
7. 配置价格后今日成本变化。
8. RPM/TPM 达到阈值显示 WARNING/CRITICAL。
9. 修改模型、权限、工作区等操作后，审计页出现当前登录用户。
10. 修改模型定义不会改变历史模型调用事实。

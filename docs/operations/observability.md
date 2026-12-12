# 可观测性与运营优化速记

> 日期：2026-12-07  
> 定位：快速理解本轮可观测与运营优化的改动、实现和排查路径。  
> 参考：[上下文管理机制](../architecture/context-management.md)、
> [OBS-03～06 设计](../changelog/platform/2026-12-06-observability-obs03-06.md)、
> [联合验收方案](../changelog/platform/2026-12-07-context-observability-acceptance.md)、
> [OpenTelemetry 接入说明](opentelemetry.md)。

## 1. 一句话理解

**本轮不是单纯“多加几个指标”，而是把一次 Agent 执行变成可解释、可定位、可复盘的事实链：**

```text
请求从哪来
  -> 用了什么上下文策略
  -> 模型前后上下文多大
  -> 是否裁剪、溢出或重试
  -> 最终成功还是失败
  -> 用 requestId 串起所有日志和链路
```

记忆口诀：

```text
入口定 ID
日志带 MDC
异步传上下文
队列有指标
探针分职责
异常有终态
历史不重写
```

## 2. 总体运行链路

```text
Browser / Client
  │
  │ Nginx 生成 requestId
  ▼
Gateway
  │ X-Request-ID + MDC
  ▼
IAM / Agent / Data / Personnel
  │
  ▼
AgentDefinition -> EffectiveContextPolicy -> 模型调用
  │                         │
  │                         ├─ REACT：精确裁剪指标
  │                         └─ HARNESS：Token 估算 + 官方收敛
  │
  ├─ ContextTelemetry -> Trace Payload.metrics -> 执行链路页面
  ├─ AsyncTraceStore / AgentExecutor -> Micrometer -> Prometheus
  ├─ run 终态 + error_code -> 页面不会永久“运行中”
  └─ requestId -> Nginx / Gateway / Agent / 异步线程日志
```

两条观测主线要分清：

| 观测主线 | 回答什么问题 | 在哪里看 |
| --- | --- | --- |
| 业务 Trace | 这次 run 用了什么策略、上下文如何变化、最终为什么失败 | Agent「执行链路」页面 |
| 运行 Metrics | 队列是否堆积、线程池是否饱和、是否丢观测数据 | Prometheus / 运维指标 |

## 3. OBS-01：执行结果与调用链闭环

### 3.1 解决什么问题

以前的 run 主要只有 `RUNNING / DONE / ERROR`，会导致：

- 用户取消、超时、限流、配额不足都被混进普通失败；
- 成功率、失败率和告警口径互相污染；
- 异常只有人类可读文本，没有稳定错误码；
- 页面可能长期停在“运行中”；
- 概览统计和调用链详情对同一次 run 的理解不一致。

OBS-01 的目标是把一次 run 变成**可打开、可结束、可分类、可统计**的完整事实。

### 3.2 实际改动

统一 run 终态词表：

```text
RUNNING
SUCCESS
FAILED
CANCELLED
TIMEOUT
REJECTED
```

历史数据继续兼容读取：

```text
DONE  -> SUCCESS
ERROR -> FAILED
```

无法识别的历史脏状态按 `FAILED` 读取，不能伪装成 `RUNNING`，否则会永久污染活跃列表和成功率。

新增稳定错误码：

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

`error` 保留人类可读摘要，`errorCode` 用于统计、告警和趋势分析。

### 3.3 实现方案

```text
AgentRunTraceMiddleware
  -> 根据 Reactor Signal 和异常链分类终态
  -> AgentTraceRun.finish(status, errorCode)
  -> MyBatis 落库 md_agent_run
  -> Trace API / Overview API 读取统一词表
  -> 执行链路页面 + 概览页面
```

终态分类优先级：

```text
CANCEL
  -> CANCELLED / USER_CANCELLED

上下文溢出
  -> FAILED / CONTEXT_OVERFLOW

超时
  -> TIMEOUT / RUN_TIMEOUT

429 / rate limit
  -> REJECTED / RATE_LIMITED

quota / budget
  -> REJECTED / QUOTA_EXCEEDED

其它异常
  -> FAILED / INTERNAL_ERROR
```

取消优先于普通异常：用户取消期间产生的中断异常不能被误判为系统故障。

### 3.4 页面和统计变化

- 调用链根节点显示 `runStatus` 和 `errorCode`；
- run 详情不会再因为只有错误文本而无法分类；
- 概览统计区分成功、失败、取消、超时和拒绝；
- “需关注失败 Agent”同时统计 `FAILED / TIMEOUT / REJECTED`，并兼容旧 `ERROR`；
- 调用链能展开 Agent、模型、工具、子 Agent 等节点；
- 异常 run 最终进入明确终态，不会永久转圈。

快速记忆：

```text
状态说明“结果是什么”
errorCode 说明“为什么”
调用链说明“发生在哪一步”
概览统计说明“影响多少”
```

## 4. OBS-02：requestId 日志关联

### 4.1 解决什么问题

一次 Agent 请求会经过 Nginx、Gateway、Agent、Reactor、工具线程和线程池。
如果各层各自生成 ID，线上只能按时间猜日志。

OBS-02 的目标是：

```text
响应头一个 requestId
  -> 找到同一次请求的 Nginx access log
  -> 找到 Gateway 日志
  -> 找到 Agent 日志
  -> 找到异步线程和下游阶段日志
```

### 4.2 实际改动

- Nginx 使用 `$request_id` 作为入口 ID；
- Nginx 把 ID 写入请求头、响应头和 access log；
- Gateway 复用上游合法 ID；
- 业务服务通过公共 WebFilter 复用同一个 ID；
- `X-Request-ID` 同时进入 Reactor Context 和 MDC；
- 异步线程使用 `TaskDecorator` 和 `wrapSupplier` 继续传播；
- 异常响应也返回 `X-Request-ID`；
- Nginx 使用 `proxy_hide_header`，外部最终只看到一份响应头。

入口 ID 规则：

```text
[A-Za-z0-9][A-Za-z0-9._:-]{7,127}
```

非法或缺失时重新生成 UUID，然后统一转为小写，防止 Header 注入和日志放大。

### 4.3 三类日志如何对齐

| 日志位置 | 关键字段 | 用途 |
| --- | --- | --- |
| Nginx access log | `request_id`、upstream、耗时、状态码 | 确认入口、路由和总耗时 |
| Gateway 日志 | `requestId` | 确认鉴权、平台准入和下游路由 |
| Agent 日志 | `requestId` + run/session/agent | 定位模型、工具、上下文和异常 |

上线验收要求：

- 外部响应只有一个 `X-Request-ID`；
- Nginx、Gateway、Agent 使用同一个 ID；
- `boundedElastic` 和 AgentExecutor 日志仍保留 ID；
- 上下文溢出、超时和工具异常能通过同一 ID 找到完整日志。

OBS-02 与 OBS-04 的区别：

- **OBS-02 重点是“日志能按 ID 关联”**；
- **OBS-04 重点是“ID 如何跨 Nginx、Gateway、业务服务和 Sandbox 透传”**。

当前边界：Sandbox Java SDK `2.1.0-BETA1` 没有自定义 Header Hook，上游 requestId 还不能自动传入
Sandbox；Sandbox Runtime 会生成独立 ID，并记录 `sandbox_id`。

## 5. 可解析 ID 规范

### 5.1 设计目标

- 一眼看出 ID 类型：`req`、`trc`、`run` 前缀明确；
- 不查数据库也能看到大致发生时间；
- 从 ID 能看出请求来自哪个边界、哪个业务域、什么 HTTP 方法；
- 保留足够的随机熵，不牺牲唯一性；
- 旧 UUID、旧 runId 继续可读，不做强制数据回写。

### 5.2 格式

```text
req-<时间>-edge-<业务域>-<HTTP方法>-<32位随机>
trc-<时间>-edge-<业务域>-<HTTP方法>-<32位随机>
run-<时间>-<6位随机>
```

时间格式：

```text
yyyyMMddtHHmmssSSS+0800
例：20261207t184512123+0800
```

线上示例：

```text
req-20261207t055531444+0000-edge-web-head-652e960923e6d93f39acdf44db5a6b9f
trc-20261207t055531444+0000-edge-web-head-652e960923e6d93f39acdf44db5a6b9f
run-20261207t135248526+0800-aeqnno
```

### 5.3 各字段含义

| 字段 | 含义 | 示例 |
| --- | --- | --- |
| kind | ID 类型 | `req` / `trc` / `run` |
| time | 本地时间、毫秒、UTC 偏移 | `20261207t184512123+0800` |
| origin | 生成边界 | `edge` / `svc` / `sandbox` |
| scope | 业务域 | `agent` / `data` / `personnel` / `iam` / `nacos` / `web` |
| method | HTTP 方法 | `get` / `post` / `put` / `delete` |
| random | 唯一性随机段 | Nginx request_id 或 UUID 片段 |

`req` 和 `trc` 在 Nginx 使用同一个 `$request_id` 随机基座，因此两者既能明确区分，
又能快速确认属于同一次入口请求。

### 5.4 日志展示

统一日志前缀扩展为：

```text
[requestId=...] [traceId=...] [runId=...] [agent=...]
```

非 Agent 日志的 `runId` 为空；Agent 执行期间由 Trace Middleware 注入当前 runId 和 agentName。

### 5.5 使用边界

- ID 是诊断标识，不是鉴权 token，不能替代 JWT；
- ID 中不要放用户 ID、手机号、Prompt 等敏感业务信息；
- 旧 UUID 和旧 runId 仍可继续接收、查询和排序；
- 新 runId 的时间段定长，保证新数据仍可按时间排序；
- 需要程序解析时优先使用公共 `StructuredId.parseTimestamp`，不要按连字符盲拆时区。

## 6. 本轮改了什么

| 能力 | 改动 | 使用价值 |
| --- | --- | --- |
| OBS-01 执行闭环 | 补齐 run 终态、失败分类和调用链展示 | 失败不是永久转圈，能判断失败阶段 |
| OBS-02 日志关联 | 响应头 requestId 对齐 Nginx、Gateway、Agent 和异步日志 | 一个 ID 可以串起整次请求 |
| OBS-04 跨服务透传 | Nginx、Gateway、业务服务和 Sandbox Runtime 统一处理 ID | 主业务 HTTP 链路端到端关联 |
| OBS-03 容量自监控 | Trace 队列和 AgentExecutor 暴露 Micrometer 指标 | DB 慢、队列满、线程池饱和能提前发现 |
| OBS-05 异步上下文 | Reactor Context、MDC、TaskDecorator、CompletableFuture 统一传播 | 异步线程日志不会丢 requestId |
| OBS-06 健康语义 | 区分 liveness / readiness / startup | DB 故障只摘流量，不误杀进程 |
| 管理端点保护 | Gateway 只放行健康端点，Prometheus 不暴露公网 | 运维指标可达，管理面不被外部访问 |
| 上下文观测 | 推理节点记录策略、预算、前后 Token、裁剪、Flush | 从“感觉上下文变差”变成可量化证据 |
| 历史事实保护 | 新配置只影响新 run | 回看旧 run 时仍显示当时真实策略 |

## 7. 核心实现方案

### 7.1 公共 Request/MDC Starter

新增：

```text
md-observability-webflux-spring-boot-starter
```

它统一解决：

- 读取、校验、生成 `X-Request-ID`；
- 把 requestId 写入 Reactor Context、MDC 和 exchange attributes；
- 开启 Reactor 自动上下文传播；
- 为普通线程池统一提供 `MdcTaskDecorator`；
- 在异常响应上继续返回 `X-Request-ID`。

没有在各服务里重复实现 WebFilter，避免 Gateway、IAM、Agent、Data、Personnel 行为漂移。

### 7.2 requestId 如何贯通

```text
Nginx $request_id
  -> Gateway
  -> 下游服务
  -> Reactor boundedElastic
  -> AgentExecutor
  -> CompletableFuture
```

关键规则：

- Nginx 是入口 ID 的生成者；
- 下游只复用合法 ID，不重复生成；
- ID 会统一转小写；
- 非法 ID 会被替换，防止 Header 注入和日志放大；
- Nginx 使用 `proxy_hide_header`，外部响应只有一个 `X-Request-ID`。

### 7.3 异步上下文不丢

`MdcTaskDecorator` 在任务提交时复制完整 MDC，执行结束后恢复工作线程原 MDC。

覆盖场景：

- Spring 普通线程池；
- `agentExecutor`；
- Reactor `boundedElastic`；
- 不受线程池装饰器管理的三路 `CompletableFuture.supplyAsync`，使用 `wrapSupplier`。

复制完整 MDC 而不是只复制 requestId，是为了以后加入 `traceId`、`spanId`、`runId`、
`agentName` 时不用再次修改线程池。

### 7.4 上下文如何被观测

每次推理节点在业务 trace 的 `Payload.metrics` 中记录：

| 指标 | 回答的问题 |
| --- | --- |
| `contextPolicyMode` | 用了 OFF / DEFAULT / CUSTOM 中的哪一种 |
| `contextBudgetTokens` | 本次上下文预算多少 |
| `contextTokensBefore` | 调用前约多大 |
| `contextTokensAfter` | 裁剪/压缩后多大 |
| `contextToolResultsPruned` | 裁掉多少旧工具结果 |
| `contextMessagesDropped` | 删掉多少旧消息 |
| `contextTruncated` | 是否发生文本截断 |
| `contextOverflowRetried` | 是否发生 overflow 紧急重试 |
| `contextMemoryFlushMode / Interval` | HARNESS 记忆 Flush 策略 |

实现边界：

- 指标包含在现有 trace payload 中；
- 不新增事件类型；
- 不新增数据库表；
- REACT 是守卫精确值；
- HARNESS 主要是输入 Token 估算，不冒充框架内部压缩次数。

### 7.5 Trace 队列自监控

`AsyncTraceStore` 仍是：

```text
有界队列 + 单消费者 + 保序批量写库
```

原则是：

- 队列满时丢观测尾部，不阻塞真实 Agent 调用；
- 但丢了多少必须有指标；
- 落库失败要按实际事件条数累计；
- 关停时尽力刷盘，超时放弃剩余任务并计数。

主要指标：

```text
agent_trace_archive_queue_depth
agent_trace_archive_queue_capacity
agent_trace_archive_accepted_tasks_total
agent_trace_archive_dropped_tasks_total
agent_trace_archive_failed_batches_total
agent_trace_archive_failed_events_total
agent_trace_archive_failed_runs_total
agent_trace_archive_write_duration_seconds
```

### 7.6 AgentExecutor 自监控

线程池仍是 `core=4 / max=32 / queue=1000`，新增：

```text
agent_executor_active
agent_executor_queue_depth
agent_executor_queue_capacity
agent_executor_pool_size
agent_executor_submitted_tasks
agent_executor_completed_tasks
agent_executor_rejected_tasks_total
```

拒绝策略仍是抛出 `RejectedExecutionException`，但先累加 Counter，并在异常中带出
active 和 queue 尺寸。

### 7.7 健康探针不是一套探针打天下

| 探针 | 判断内容 | 失败后的动作 |
| --- | --- | --- |
| startup | 应用是否完成启动 | 启动宽限期内继续等待 |
| liveness | 进程/事件循环是否还活着 | 必要时重启容器 |
| readiness | 是否可以接收流量，包含 DB 等依赖 | 从 Service 摘流量，不重启 |

健康分组：

```text
liveness  = livenessState + ping
readiness = readinessState + db（Gateway 无 db）
startup   = 复用 liveness
```

关键效果：数据库故障时 Pod 变 NotReady，但 liveness 不会因数据库抖动反复重启。

### 7.8 管理端点保护

Gateway 只放行：

```text
/actuator/health*
```

Agent Prometheus：

```text
/agent-platform/actuator/prometheus
```

公共入口访问返回 404；Prometheus 直接从 Pod/Service 的集群内地址抓取。

## 8. 运维排查顺序

遇到一次异常 run，建议固定按下面顺序看：

```text
1. 页面状态：RUNNING / SUCCESS / FAILED / CANCELLED / TIMEOUT / REJECTED
2. error_code：是否 CONTEXT_OVERFLOW、USER_CANCELLED、限流、配额等
3. requestId：查 Nginx -> Gateway -> Agent -> 异步线程日志
4. 推理节点 metrics：策略、预算、前后 Token、裁剪、重试、Flush
5. 运行指标：队列深度、丢弃、写入耗时、线程池拒绝
6. 调策略或容量，产生新 run
7. 对比新旧 run，确认优化有效
```

最常用的判断：

| 现象 | 优先查看 |
| --- | --- |
| 页面一直转圈 | run 终态、error_code、Agent 异常日志 |
| 不知道日志属于哪次请求 | 响应头 requestId + Nginx access log |
| 上下文突然变大 | `contextTokensBefore/After`、预算、裁剪指标 |
| HARNESS 记忆太频繁 | `contextMemoryFlushMode / Interval` |
| Trace 页面缺节点 | queue depth、dropped counter、write duration |
| 异步任务报线程池满 | `agent_executor_active / queue_depth / rejected_tasks` |
| 数据库故障后 Pod 被重启 | readiness/liveness 分组是否正确 |

## 9. 历史 run 为什么不能重写

配置改变只影响后续新 run。

```text
run 1：DEFAULT / 80K
修改配置为 CUSTOM / 100
run 2：CUSTOM / 100
```

重新打开 run 1，仍必须显示 `DEFAULT / 80K`。

原因是 trace 记录的是“当时实际发生的事实”，不是“按当前配置重新解释的结果”。

## 10. 当前能力边界

已经做到：

- 浏览器 HTTP 主链路 requestId 贯通；
- Reactor 和 AgentExecutor 异步线程 MDC 传播；
- 上下文策略、Token 和裁剪过程可在 trace 中解释；
- Trace 队列和线程池具备运行指标；
- 健康探针按职责分组；
- 异常 run 有明确终态和错误码。

仍未完成：

- Sandbox Java SDK `2.1.0-BETA1` 没有自定义 Header Hook，上游 requestId 还不能自动传入 Sandbox；
  Runtime 会生成独立 requestId 并记录 `sandbox_id`；
- 当前只有 Agent 暴露 Prometheus endpoint，其它服务尚未统一接入；
- 上下文指标在业务 trace，不在 Prometheus；
- 尚未接 OTEL span 导出、统一告警规则和 Grafana Dashboard；
- HARNESS 内部实际压缩次数暂不可得，只能看 Token 估算和配置策略。

## 11. 线上验收结果

2026-12-06 部署验收：

| 项目 | 结果 |
| --- | --- |
| 门户与静态页面 | `/`、`/agent/`、`/data/`、`/personnel/` 均为 200 |
| Agent liveness | 200 |
| Agent readiness | 200 |
| 外部 `X-Request-ID` 数量 | 1 |
| Nginx access log | requestId 与响应头一致 |
| 公共 Prometheus 入口 | 404，符合设计 |
| 集群内 Agent 指标 | 可读取且值为有效数字 |

当前部署相关镜像记录见
[OBS 部署文档](../changelog/platform/2026-12-06-observability-obs03-06.md#82-2026-12-06-实际部署结果)。

## 12. 最值得记住的 10 个不变量

1. 入口 requestId 只生成一次，下游复用。
2. 日志没有 requestId 时不能伪装成某次请求。
3. 异步线程必须显式传播 Reactor Context 和 MDC。
4. 观测数据可以丢，但“丢了多少”必须有指标。
5. Trace 队列绝不反向阻塞 Agent 主流程。
6. readiness 失败摘流量，liveness 失败才考虑重启。
7. 上下文指标必须对应当次 run，不能对应当前最新配置。
8. 历史 run 的策略和指标不能重写。
9. 所有异常最终必须进入明确终态。
10. Prometheus 指标走集群内抓取，不通过公共管理入口暴露。

## 13. 快速回忆版

```text
一个目标：
  一次 run 可解释、可定位、可复盘

OBS-01：
  状态说明结果，errorCode 说明原因
  调用链说明发生在哪一步

OBS-02：
  一个 requestId 串起 Nginx、Gateway、Agent 和异步日志

两条主线：
  业务 Trace = 上下文和调用过程
  运行 Metrics = 队列和线程池容量

三层上下文观测：
  策略 -> Token 前后变化 -> 裁剪/重试结果

三种健康探针：
  startup 等启动
  readiness 决定是否接流量
  liveness 决定是否重启

七个记忆词：
  ID、MDC、异步、队列、指标、终态、历史
```


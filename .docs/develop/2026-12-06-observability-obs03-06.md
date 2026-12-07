# 可观测性 OBS-03～OBS-06 设计与改动说明

> 日期：2026-12-06  
> 范围：trace 归档自监控、requestId 全链路关联、Reactor/MDC 上下文传播、liveness/readiness 分组  
> 关联路线图：[平台成熟度路线图 §3.5](../../agent-platform/docs/develop/2026-11-17_platform-maturity-roadmap.md)

## 1. 目标与拆分

本轮完成路线图中 OBS-03～OBS-06：

| 编号 | 目标 | 本轮结果 |
| --- | --- | --- |
| OBS-03 | trace 队列和 Agent 线程池自监控 | 已暴露队列深度、丢弃、落库失败、线程池活跃/排队/拒绝等指标 |
| OBS-04 | Nginx、网关、Agent、Sandbox requestId 透传 | HTTP 主链路已统一 requestId；Sandbox Runtime 可接收/生成并响应 requestId |
| OBS-05 | MDC 和 Reactor/TaskDecorator 上下文传播 | 新增公共 WebFlux observability starter；Reactor、普通线程池和 CompletableFuture 已覆盖 |
| OBS-06 | 区分 liveness/readiness/startup | 五个服务补齐 Actuator 健康分组，K8s 探针改为分组端点 |

## 2. 总体设计

### 2.1 为什么新增公共 starter

requestId 和 MDC 传播不是 Agent 独有逻辑。网关、IAM、数据平台、人事平台和 Agent 都使用 WebFlux，如果每个服务各写一份 WebFilter，很快会出现以下漂移：

- 有的服务接受任意请求头，有的服务校验；
- 有的服务在异常响应上不返回 requestId；
- Reactor 自动上下文传播有的开启、有的没有；
- TaskDecorator 复制 MDC 的时机不同。

因此新增：

`md-observability-webflux-spring-boot-starter`

它只解决请求关联和线程上下文传播，不负责 OTEL exporter、Grafana Dashboard 或告警规则，避免和后续 OBS-07 的完整可观测 starter 混淆。

### 2.2 requestId 数据流

```text
Browser / Client
      │
      │ Nginx $request_id
      ▼
md-gateway
      │ X-Request-ID
      ▼
IAM / Agent / Data / Personnel
      │
      ▼
AgentExecutor / Reactor boundedElastic / CompletableFuture
```

Nginx 使用 `$request_id` 结合时间、来源、业务域和 HTTP 方法生成结构化
`X-Request-ID / X-Trace-ID`，并同时写请求头和响应头。下游 `RequestContextWebFilter`
读取安全格式的值；缺失或非法时生成同构 ID。这样可以避免外部请求头把换行或伪造字段注入日志。

### 2.3 Reactor 与 MDC

`RequestContextWebFilter` 将 requestId 和 traceId 同时放入：

- Reactor Context：`RequestIdentity.CONTEXT_KEY`
- Reactor Context：`RequestIdentity.TRACE_CONTEXT_KEY`
- MDC：`requestId` / `traceId`
- 当前 exchange attributes

公共 auto-configuration 注册 Micrometer `ThreadLocalAccessor`，并启用：

```java
Hooks.enableAutomaticContextPropagation();
```

因此 `subscribeOn(Schedulers.boundedElastic())` 后，日志仍能拿到同一个 requestId。

普通线程池通过 `MdcTaskDecorator` 在任务提交时复制完整 MDC Map，任务完成后恢复工作线程原值，避免线程复用导致上下文串数据。

`IntelligentRetrievalServiceImpl` 中三个不受 TaskDecorator 管理的 `CompletableFuture.supplyAsync` 已显式包装。

### 2.4 日志格式

各服务 console pattern 增加：

```text
[requestId=%X{requestId:-}] [traceId=%X{traceId:-}] [runId=%X{runId:-}] [agent=%X{agentName:-}]
```

没有 requestId 的启动日志、定时任务或后台线程该字段为空，不会伪装成某一次 HTTP 请求。

## 3. OBS-03：trace 队列与 Agent 线程池指标

### 3.1 Trace 归档指标

`AsyncTraceStore` 接入 Micrometer，指标如下：

| Micrometer 名称 | 类型 | 含义 |
| --- | --- | --- |
| `agent.trace.archive.queue.depth` | Gauge | 当前待写任务数 |
| `agent.trace.archive.queue.capacity` | Gauge | 配置的队列容量 |
| `agent.trace.archive.accepted.tasks` | Counter | 成功入队的任务数 |
| `agent.trace.archive.dropped.tasks` | Counter | 队列满或关停后丢弃的任务数 |
| `agent.trace.archive.failed.batches` | Counter | 批处理异常次数 |
| `agent.trace.archive.failed.events` | Counter | 事件落库失败后实际丢弃的事件数 |
| `agent.trace.archive.failed.runs` | Counter | run 快照落库失败次数 |
| `agent.trace.archive.write.duration` | Timer | 落库耗时 |

写入耗时按 `operation=events|run` 区分。

设计取舍：

- 队列仍使用 `offer`，绝不阻塞 Agent 线程；
- 观测数据可以丢，但“丢了多少”必须能从指标读到；
- 内部 `droppedTasks()` 改为读取同一个 Counter，测试和监控不会出现两套口径；
- 落库失败按实际事件条数累加，避免一次批量失败只显示为 1。

### 3.2 AgentExecutor 指标

`agentExecutor` 保留原有 `4 / 32 / queue=1000` 配置，同时暴露：

| Micrometer 名称 | 类型 | 含义 |
| --- | --- | --- |
| `agent.executor.active` | Gauge | 活跃线程数 |
| `agent.executor.queue.depth` | Gauge | 当前排队任务数 |
| `agent.executor.queue.capacity` | Gauge | 队列容量 |
| `agent.executor.pool.size` | Gauge | 当前线程池大小 |
| `agent.executor.submitted.tasks` | Gauge | 累计提交任务数 |
| `agent.executor.completed.tasks` | Gauge | 累计完成任务数 |
| `agent.executor.rejected.tasks` | Counter | 队列满后的拒绝数 |

拒绝策略仍然抛 `RejectedExecutionException`，但在抛出前先累加 counter，并在异常消息中带 active/queue 尺寸。

### 3.3 Prometheus

Agent 服务新增 `micrometer-registry-prometheus`，暴露：

```text
/agent-platform/actuator/prometheus
```

Deployment 增加标准 Prometheus annotations：

```yaml
prometheus.io/scrape: "true"
prometheus.io/path: /agent-platform/actuator/prometheus
prometheus.io/port: "9091"
```

如果集群使用 Prometheus Operator，应把 annotations 替换为 `ServiceMonitor`/`PodMonitor`；应用侧指标名不变。

Gateway 增加 `ManagementPathGuardWebFilter`：外部经网关只能访问各平台的
`/actuator/health*`，`/agent-platform/actuator/prometheus` 等其它管理端点返回 404。
Prometheus 应直接抓取 Pod/Service 的集群内地址。

## 4. OBS-04：requestId 透传

### 4.1 Nginx

`deploy/demo/images/default.conf` 中：

- `X-Request-ID` 使用 `$request_id`；
- 代理到 Gateway 时使用 `proxy_set_header X-Request-ID $request_id`；
- 响应使用 `add_header X-Request-ID $request_id always`；
- access log 增加 `request_id` 和 `upstream`。

K8s Demo 实际会用 `deploy/demo/k8s/30-frontend.yaml` 里的 ConfigMap 覆盖镜像配置，
因此同一套 Nginx 指令已同步到该 ConfigMap；只改镜像内配置不会在集群生效。

### 4.2 Gateway 与业务服务

公共 WebFilter 的执行顺序是 `HIGHEST_PRECEDENCE`，先于安全和业务路由执行。

- Gateway 对下游转发 mutated request，因此 Agent 读取到同一个 id；
- 业务服务不会重新生成已有合法 id；
- 错误响应也通过 `beforeCommit` 写回 `X-Request-ID`。

### 4.3 Sandbox Runtime

`sandbox-runtime/server.py` 已增加：

- 读取 `X-Request-ID`；
- 缺失或非法时生成本次 Sandbox HTTP 请求 id；
- 响应头返回 `X-Request-ID`；
- 日志 filter 自动附加 `request_id`；
- 同时记录 SDK 已有的 `X-Sandbox-ID`，用于按沙箱实例关联。

#### 当前 SDK 限制

当前依赖 `agentscope-extensions-sandbox-kubernetes:2.1.0-BETA1` 的 `SandboxConnector` 只注入固定的 `X-Sandbox-*` 头，没有提供自定义 HTTP header hook。

因此现状是：

- 上游 requestId 可以完整到达 Agent；
- Sandbox Runtime 自身具备接收和返回 requestId 的能力；
- 但当前 SDK 发起的 Sandbox HTTP 请求不会自动携带上游 `X-Request-ID`；
- Runtime 会生成独立 request_id，并记录 `sandbox_id`。

这不是静默降级。后续 SDK 暴露 header hook 或升级依赖时，只需把当前 MDC requestId 注入 connector，Runtime 无需再改。

## 5. OBS-05：上下文传播设计

### 5.1 requestId 安全规则

`RequestIdentity.resolve` 只接受：

```text
[A-Za-z0-9][A-Za-z0-9._:+\-]{7,127}
```

规则目的：

- 防止 CRLF 注入；
- 防止超长 header 放大日志；
- 不接受空串和过短值；
- 统一转小写，避免筛选中出现大小写变体。

### 5.2 TaskDecorator

`MdcTaskDecorator` 复制的是完整 MDC，而不是只复制 requestId。这样未来加入以下字段时无需再次改线程池：

- `traceId`
- `spanId`
- `runId`
- `agentName`

实现保证：

1. 提交线程的 MDC 在任务提交时快照；
2. 工作线程执行前设置快照；
3. 执行结束恢复工作线程原 MDC；
4. 工作线程原本为空时执行 `MDC.clear()`。

### 5.3 CompletableFuture

默认 `ForkJoinPool.commonPool()` 不会自动继承 WebFlux 的 MDC。混合检索的三路并发请求已使用 `wrapSupplier`，保证 ES 检索日志仍带 requestId。

## 6. OBS-06：健康探针设计

### 6.1 分组语义

所有存在外部启动依赖的服务统一配置：

- `liveness`：`livenessState,ping`
- `readiness`：`readinessState,db`

网关没有数据库依赖，readiness 只包含 `readinessState`。

原则：

- 数据库故障应停止导流，但不能触发 liveness 重启；
- 进程死锁、事件循环失效才触发 liveness；
- startup 复用 liveness，给应用充足初始化时间。

### 6.2 K8s 路径

| 服务 | Liveness / Startup | Readiness |
| --- | --- | --- |
| IAM | `/actuator/health/liveness` | `/actuator/health/readiness` |
| Gateway | `/actuator/health/liveness` | `/actuator/health/readiness` |
| Agent | `/agent-platform/actuator/health/liveness` | `/agent-platform/actuator/health/readiness` |
| Data | `/data-platform/actuator/health/liveness` | `/data-platform/actuator/health/readiness` |
| Personnel | `/personnel-platform/actuator/health/liveness` | `/personnel-platform/actuator/health/readiness` |

Gateway 和 IAM 本轮补齐 `spring-boot-starter-actuator`，不再使用 TCP 探针判断健康。

### 6.3 安全白名单

已增加：

```text
/actuator/health/**
/actuator/prometheus   # 仅 Agent
```

健康分组路径必须在白名单内，否则 K8s 探针会得到 401。

## 7. 配置矩阵

| 服务 | Request/MDC starter | Actuator | Prometheus | Liveness/Readiness |
| --- | --- | --- | --- | --- |
| Gateway | 是 | 是 | 否 | 是 |
| IAM | 是 | 是 | 否 | 是 |
| Agent | 是 | 是 | 是 | 是 |
| Data | 是 | 是 | 否 | 是 |
| Personnel | 是 | 是 | 否 | 是 |

## 8. 发布与线上部署记录

### 8.1 发布步骤

1. 执行 OBS-01 的数据库迁移：`trace-outcome-upgrade-2026-12-06.sql`。
2. 更新 Nacos 配置：
   - `md-agent-platform` 和 `md-agent-platform.yaml`
   - `md-gateway` 和 `md-gateway.yaml`
   - `md-iam` 和 `md-iam.yaml`
   - `personnel-platform` 和 `personnel-platform.yaml`

   运行时实际订阅不带 `.yaml` 的 dataId，但环境中同时存在带扩展名的历史副本。
   两套 dataId 必须同步更新，否则控制台修改与运行时读取的配置可能不一致。

3. 重新构建并发布 IAM、Gateway、Agent、Data、Personnel 和前端镜像。
4. 应用新的 K8s Deployment 与 Frontend ConfigMap/Ingress。
5. 确认 Prometheus 能抓取 Agent annotations。
6. 验证以下端点：

```text
/agent-platform/actuator/health/liveness
/agent-platform/actuator/health/readiness
/agent-platform/actuator/prometheus
```

### 8.2 2026-12-06 实际部署结果

部署目标：

```text
主机：ubuntu@106.53.145.158
命名空间：md-admin-platform
入口：http://106.53.145.158:30981/
备份目录：/apps/md-admin-platform/backups/obs03-06-20261206-103113
```

| Deployment | 实际镜像 | 状态 |
| --- | --- | --- |
| md-iam | `md-iam:v20261206-obs1` | 1/1 Ready |
| md-gateway | `md-gateway:v20261206-obs2` | 1/1 Ready |
| md-agent-platform | `md-agent-platform:v20261206-obs2` | 1/1 Ready |
| md-frontend | `md-frontend:v20261206-obs1` | 1/1 Ready |
| md-personnel-platform | `md-personnel-platform:v20261206-obs1` | 保持原配置 0 副本 |
| nacos | `md-nacos-runtime:v20261206` | 1/1 Ready |

数据库已执行 `trace-outcome-upgrade-2026-12-06.sql`，确认
`md_agent_run.error_code` 字段存在。部署前已备份后端 JAR、K8s/Nacos 配置和
前端 HTML；备份不包含数据库数据，数据库回滚需按第 11 节单独处理。

## 9. 验收用例

### requestId

- 外部请求经 Nginx 后，Gateway 和 Agent 日志中的 `requestId` 相同；
- 异常响应 Header 仍有 `X-Request-ID`；
- Gateway 生成后 Agent 不重新生成；
- Reactor `boundedElastic` 中的日志仍带 requestId；
- AgentExecutor 执行线程日志仍带 requestId。
- Nginx 使用 `proxy_hide_header` 清理上游同名头，外部最终只收到一个
  `X-Request-ID`。

### 指标

- 人为填满 trace 队列，`agent_trace_archive_dropped_tasks_total` 增加；
- 线程池饱和时 `agent_executor_rejected_tasks_total` 增加；
- `/agent-platform/actuator/prometheus` 能看到上述指标；
- 队列落库失败时 failed counter 增加。

### 健康探针

- 停数据库：readiness 变 DOWN，Pod 停止接流量；
- liveness 仍 UP，Pod 不被数据库故障反复重启；
- 恢复数据库后 readiness 自动恢复；
- 应用启动期间 startup 未通过前，liveness 不提前杀容器。

### 2026-12-06 线上验收

公共入口验证：

| 路径 | 状态 |
| --- | --- |
| `/` | 200 |
| `/agent/` | 200 |
| `/data/` | 200 |
| `/personnel/` | 200 |
| `/agent-platform/actuator/health/liveness` | 200 |
| `/agent-platform/actuator/health/readiness` | 200 |
| `/agent-platform/actuator/prometheus` | 404，符合管理端点保护设计 |

requestId 实测：

```text
响应头 X-Request-ID：c823ab57c4ecd03e9479e5e0da75b92f
响应头数量：1
Nginx：request_id=c823ab57c4ecd03e9479e5e0da75b92f
```

Agent Deployment 已带 Prometheus annotations，直接访问 Pod/Service 的
`/agent-platform/actuator/prometheus` 可取得以下指标，值为有效数字：

```text
agent_executor_active
agent_executor_queue_capacity
agent_executor_rejected_tasks_total
agent_trace_archive_queue_capacity
agent_trace_archive_queue_depth
agent_trace_archive_dropped_tasks_total
```

## 10. 自动验证

本轮执行结果：

- `md-common-core` + observability starter：6 个测试通过；
- Agent trace、状态、metrics、线程池相关测试：66 个通过；
- IAM 全量测试：21 个通过；
- Gateway 管理端点保护测试：2 个通过；
- 全仓相关 18 个 Maven 模块 `test-compile` 通过；
- Sandbox Runtime `python -m py_compile server.py` 通过。

额外启动 Gateway 做运行态验证：

- `/actuator/health/readiness` 返回 200/UP；
- `/actuator/health/liveness` 返回 200/UP；
- 带 `X-Request-ID: REQ-OBS-12345678` 请求时，响应头统一为小写后的
  `req-obs-12345678`；
- 不带头时自动生成结构化 ID 并写回响应头。

## 11. 回滚

- Nginx：移除 `X-Request-ID` 注入和 access log 字段，恢复原配置；
- 服务：暂时移除 observability starter 依赖即可停止 Filter/TaskDecorator；
- Prometheus：移除 Agent annotations，不影响业务；
- 探针：临时回退到 TCP Socket，但这会重新丢失依赖健康语义；
- 数据库：`trace-outcome-upgrade-2026-12-06.sql` 新增了
  `md_agent_run.error_code`；若确认无代码读取该字段，可执行
  `ALTER TABLE md_agent_run DROP COLUMN error_code` 回滚。执行前应先备份
  `md_agent_run` 并停止新版本写入。

## 12. 已知限制与下一步

1. Sandbox Java SDK 尚无自定义 header hook，上游 requestId 暂不能自动传到 Runtime。
2. 本轮只暴露 Agent Prometheus endpoint；其它服务指标统一接入留给 OBS-07 公共 observability starter。
3. MDC 当前携带 requestId、traceId、runId、agentName；OTEL spanId 接入后由同一个 TaskDecorator 自动复制。
4. 后续需要补充 Prometheus 告警规则和 Grafana Dashboard，不在本轮代码范围。

## 13. 2026-12-07：可解析 ID 规范升级

新 ID 格式：

```text
req-<时间>-edge-<业务域>-<HTTP方法>-<32位随机>
trc-<时间>-edge-<业务域>-<HTTP方法>-<32位随机>
run-<时间>-<6位随机>
```

时间段：

```text
yyyyMMddtHHmmssSSS+0800
例：20261207t184512123+0800
```

示例：

```text
req-20261207t055531444+0000-edge-web-head-652e960923e6d93f39acdf44db5a6b9f
trc-20261207t055531444+0000-edge-web-head-652e960923e6d93f39acdf44db5a6b9f
run-20261207t135248526+0800-aeqnno
```

实现结果：

- Nginx 负责生成入口 `req` / `trc`，并记录到 access log；
- Java 公共 `StructuredId` 提供同构兜底和 `parseTimestamp`；
- Agent runId 改为 `run + 毫秒时间 + 随机段`；
- Sandbox Runtime 在 SDK 未透传 Header 时生成同构 `req` / `trc`；
- 日志 pattern 统一展示 requestId、traceId、runId、agentName；
- 旧 UUID、旧 runId 继续兼容读取。

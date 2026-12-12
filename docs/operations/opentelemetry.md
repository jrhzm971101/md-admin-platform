# OpenTelemetry 接入说明

> 更新时间：2026-12-12  
> 范围：公共 Tracing 能力覆盖全部后端；首轮 POC 仅滚动 Gateway、Agent。  
> 不部署 Prometheus Server。

## 1. 目标与边界

平台同时保留两条链路：

| 链路 | 责任 |
| --- | --- |
| Micrometer Tracing / OpenTelemetry | 标准 W3C `traceparent`、跨服务 Span、HTTP/JDBC/ES 客户端 Span |
| 自研 `AgentRunTraceMiddleware` | runId、上下文预算、裁剪、工具结果摘要、业务调用树 |

OTel 不会替代业务 Trace；`requestId`、业务 `correlationTraceId`、`runId` 会作为 Span 属性补充关联。

## 2. 版本与依赖

- OpenTelemetry API/SDK/Exporter：`1.68.0`
- OpenTelemetry incubator：`1.68.0-alpha`
- Micrometer Tracing Bridge：由 Spring Boot BOM 管理
- JDBC Observation：`datasource-micrometer-spring-boot:1.5.1`
- OTLP sender：JDK `HttpClient`，避免与 AgentScope 的 OkHttp 版本竞争

统一版本由根 `pom.xml` 显式锁定。修改依赖后运行：

```bash
mvn -pl agent-platform/md-agent-server -am dependency:tree \
  -Dincludes=io.opentelemetry:*
```

最终依赖树中不应出现混装的 `1.49.0` 与 `1.68.0`。

## 3. Agent Span

Agent 使用官方 `OtelTracingMiddleware`，与业务 Trace Middleware 同时挂载：

```text
AgentRunTraceMiddleware
  -> OtelTracingMiddleware
  -> AgentScope 内建 Middleware
```

生成：

```text
invoke_agent <agent>
  ├─ chat <model>
  └─ execute_tool <tool>
```

模型 Span 包含 GenAI Token 属性；官方 Middleware 默认不采集 Prompt、模型正文或工具参数正文。

## 4. 自动 Instrumentation

| 组件 | 接入方式 |
| --- | --- |
| WebFlux Server / WebClient | Spring Boot Observation + OTel Bridge |
| Reactor | Micrometer 自动上下文传播 + AgentScope Reactor Hook |
| JDBC | datasource-micrometer |
| Elasticsearch Java Client | `OpenTelemetryForElasticsearch`，关闭 search body 采集 |
| 外部 RestClient | 使用 Boot 管理的 `RestClient.Builder` |

## 5. 关联字段

日志字段：

```text
requestId
correlationTraceId
traceId
spanId
runId
agentName
```

其中 `traceId/spanId` 是标准 OTel ID，`correlationTraceId` 是原有可读业务链路 ID。

Span 属性：

```text
md.request_id
md.correlation_trace_id
md.run_id
md.agent_name
```

## 6. Collector

部署文件：

```text
deploy/demo/k8s/05-otel-collector.yaml
```

服务地址：

```text
http://otel-collector.observability.svc.cluster.local:4318
otel-collector.observability.svc.cluster.local:4317
```

当前 Collector 同时使用：

```text
debug        本地低频验收输出
otlphttp/apm -> SSH tunnel -> APM Server
```

APM Server 部署在中间件服务器 `/apps/apm-server`，只监听 `127.0.0.1:8200`。
应用服务器上的 `md-apm-tunnel.service` 将 K3s 内 `10.1.0.10:18200` 转发到 APM Server。
Processor 包含 `memory_limiter`、降噪 `filter`、`tail_sampling` 和 `batch`。
Collector 内存限制为 `192Mi`，内部 metrics 已关闭。

采样策略：

```text
应用头采：100%
Collector filter：
  - 丢弃 actuator health
  - 丢弃 Spring Security 内部过滤链 Span
  - 丢弃 Quartz 状态查询
  - 丢弃 token-revocation 定时刷新
Collector tail sampling：
  - ERROR 全采
  - 超过 1 秒的慢 Trace 全采
  - invoke_agent/chat/execute_tool 全采
  - 其余业务 Trace 10% 采样
```

APM Server 将 OTLP Trace 转换为 APM 数据流，当前写入：

```text
traces-apm-default
```

部署与 systemd 文件：

```text
deploy/observability/apm-server.yml
deploy/observability/apm-server.service
deploy/observability/apm-tunnel.service
```

## 7. 配置

基础采样率：

```yaml
management:
  tracing:
    sampling:
      probability: ${OTEL_TRACE_SAMPLE_RATE:0.1}
```

K8s 显式注入：

```text
MANAGEMENT_OTLP_TRACING_ENDPOINT=http://otel-collector.observability.svc.cluster.local:4318/v1/traces
OTEL_TRACE_SAMPLE_RATE=1.0
OTEL_RESOURCE_ATTRIBUTES=deployment.environment=prod,service.namespace=md-admin-platform
```

本地不设置 `MANAGEMENT_OTLP_TRACING_ENDPOINT` 时不会向集群 Collector 导出。

## 8. 验证

Collector 与 APM Server 健康：

```bash
kubectl -n observability get pod,svc
kubectl -n observability logs deploy/otel-collector --tail=100
systemctl status md-apm-tunnel
```

应用配置：

```bash
kubectl -n md-admin-platform exec deploy/md-agent-platform -- \
  env | grep -E 'OTEL|MANAGEMENT_OTLP'
```

产生一次 Agent 请求后，Collector 日志应出现 sampled trace 数量；应用日志应同时包含标准
`traceId/spanId` 和业务 `requestId/correlationTraceId/runId`。

ES 验证：

```bash
curl 'http://175.178.166.164:9200/_data_stream/traces-apm-default'
curl 'http://175.178.166.164:9200/traces-apm-default/_search?size=1'
```

## 9. 当前限制

- Kibana 不在服务器部署；本地 Kibana 直接连接 `http://175.178.166.164:9200`。
- APM Server 为经典 ECS/APM 数据流路径，当前系统内存限制为 `384Mi`。
- Prometheus Server 未部署；现有 `/actuator/prometheus` 保持原状。
- OkHttp 工具和 Sandbox Runtime 尚未全部自动注入 W3C Header。
- HARNESS 框架内部压缩次数仍以自研业务 Trace 为准。

# WebFlux 原理、与 WebMVC 的区别及本项目速学指南

| 项目 | 内容 |
| --- | --- |
| 日期 | 2026-12-27 |
| 适用项目 | Agent Platform 后端及前端 Agent 控制台 |
| 目标 | 用最短时间掌握能在本项目读写代码、排错和面试表达的 WebFlux 基础 |
| 阅读方式 | 先读第 1～4 节建立模型，再结合第 5～10 节看项目代码，最后背第 11～14 节 |

> 先说结论：本项目使用的是 **Spring WebFlux + Reactor + Reactor Netty**，但并不是“业务逻辑全部非阻塞”。
> MySQL JDBC、ES 客户端、文件操作、部分工具调用仍然是阻塞的，必须通过 `Schedulers.boundedElastic()` 或业务线程池隔离。
> 学 WebFlux 的核心不是背算子，而是理解：**流的生命周期、订阅、线程切换、取消传播、背压和异步上下文。**

---

## 1. 先建立一张总图

```text
Browser / Channel
        │ HTTP
        ▼
Netty EventLoop 线程
        │
        ▼
Spring WebFlux Dispatcher
        │ 返回 Mono / Flux
        ▼
Controller
        │
        ├── 非阻塞链路：模型流、SSE、网关转发
        │
        └── 阻塞链路：JDBC / ES / 文件
                    │
                    └── boundedElastic / 业务线程池
        │
        ▼
Reactor Operator 链
        │
        ├── 事件映射：map / concatMap
        ├── 并发组合：flatMap / merge
        ├── 生命周期：usingWhen / doFinally
        ├── 超时与错误：timeout / onErrorResume
        └── 背压与流桥接：Sinks / Flux.create
        │
        ▼
SSE / JSON Response / 异步任务
```

本项目最重要的三个事实：

1. **入口是响应式的**：Controller 返回 `Mono` 或 `Flux`，流式对话返回 SSE。
2. **底层不全是响应式的**：JDBC、ES、文件、部分 MCP/工具客户端是阻塞实现。
3. **运行时自己管理流生命周期**：Chat detach、Trace 归档、执行租约、取消收口都在 Reactor 链上完成。

---

## 2. WebFlux 和 WebMVC 的核心区别

### 2.1 一句话对比

| 维度 | Spring MVC | Spring WebFlux |
| --- | --- | --- |
| 编程模型 | 一个请求通常占一个 Servlet 线程 | 一个请求由一个响应式订阅驱动，可跨线程切换 |
| 默认容器 | Tomcat / Jetty Servlet | Reactor Netty / Undertow |
| 典型返回 | `ResponseEntity<T>`、`SseEmitter` | `Mono<T>`、`Flux<T>`、`Flux<ServerSentEvent>` |
| 线程模型 | thread-per-request | 少量 event loop + 可调度任务线程 |
| IO 模型 | 阻塞 IO 为主 | 非阻塞 IO，异步回调转 Publisher |
| 背压 | Servlet API 原生不统一 | Reactive Streams 有 `request(n)` 协议 |
| 流式输出 | 可以，但需异步 Servlet 适配 | 天然支持长流、SSE、流式代理 |
| 阻塞调用 | 直接执行 | 必须切换到 `boundedElastic` 等线程 |
| 调试方式 | 线程栈较直观 | 需要理解订阅链、线程切换和信号 |

### 2.2 线程模型的本质差异

WebMVC（以 Tomcat 为例）：

```text
request 1 -> Tomcat worker thread 1 ── 等待 JDBC ──> response
request 2 -> Tomcat worker thread 2 ── 等待模型 ──> response
request 3 -> Tomcat worker thread 3 ── 等待文件 ──> response
```

请求等待阻塞资源时，线程也一直占着。并发上来需要更多线程，线程上下文切换和内存成本随之增加。

WebFlux：

```text
request 1 ─┐
request 2 ─┼─> 少量 event loop 分发信号
request 3 ─┘        │
                    ├── 模型流：非阻塞地产生 onNext
                    ├── JDBC：切到 boundedElastic
                    └── 等待时释放 event loop
```

WebFlux 的 event loop 不是“一个请求一个线程”，而是“多个请求共享少量事件循环线程”。所以 event loop 线程里绝对不应该执行：

```text
jdbcTemplate.query(...)
Files.readAllBytes(...)
Thread.sleep(...)
同步 WebClient/RestTemplate
长 CPU 计算
```

一旦 event loop 被阻塞，影响的不是单个请求，而是跑在该 event loop 上的一批连接。

### 2.3 WebFlux 并不等于“所有代码都不能阻塞”

正确理解是：

> WebFlux 要求**不能阻塞 event loop**，不是要求所有业务代码都必须写成纯非阻塞。

本项目大量使用阻塞 JDBC，因此采用：

```java
Mono.fromCallable(() -> jdbcTemplate.query(...))
    .subscribeOn(Schedulers.boundedElastic());
```

这里的执行流程是：

1. Controller 在 event loop 返回一个懒的 `Mono`
2. 订阅发生时，`subscribeOn` 把真正的 `Callable` 调度到 `boundedElastic`
3. JDBC 在弹性线程池阻塞执行
4. 结果通过 Reactor 信号回到响应式链
5. event loop 只负责发送响应，不等待 JDBC

---

## 3. Reactor 基础原理

### 3.1 Reactive Streams 的四个角色

```text
Publisher  ── 发布数据 ──>  Subscriber
    │                         │
    └── Subscription <────────┘
              │
              └── request(n) / cancel()
```

- `Publisher`：发布数据，例如 `Mono`、`Flux`
- `Subscriber`：订阅并消费数据
- `Subscription`：连接两者，支持 `request(n)` 和 `cancel()`
- `Processor/Sink`：既是发布者又是桥梁，项目里用 `Sinks.Many` 做热流

Reactor 的两个核心类型：

```text
Mono<T>  = 0 或 1 个元素
Flux<T>  = 0 到 N 个元素
```

Controller 返回 `Mono`/`Flux` 时，Spring 负责订阅它，不应该在 Controller 里手动 `subscribe()`。

### 3.2 懒执行：没有订阅就没有执行

```java
Mono<String> mono = Mono.fromCallable(() -> {
    System.out.println("执行");
    return "ok";
});
```

上面不会打印“执行”。只有订阅后才会执行：

```java
mono.subscribe();
```

WebFlux 中 Controller 返回 `Mono`，由框架订阅；测试中用 `StepVerifier` 或 `WebTestClient` 触发订阅。

### 3.3 冷流与热流

冷流：每个订阅者都从头发起一次独立执行。

```java
Flux.defer(() -> service.streamEvents())
```

每个订阅者都会重新调用 `service.streamEvents()`。

热流：事件由外部源持续推入，订阅者只收到订阅之后（或 replay buffer 中）的事件。

```java
Sinks.Many<Event> sink = Sinks.many().replay().all();
```

项目里的 Chat 后台执行和页面重连，使用的就是热流 + replay。

### 3.4 操作符的分类

| 类型 | 操作符 | 作用 |
| --- | --- | --- |
| 转换 | `map`、`flatMap`、`concatMap`、`switchMap` | 把信号转成另一个 Publisher |
| 组合 | `concat`、`merge`、`zip`、`combineLatest` | 合并多个流 |
| 过滤 | `filter`、`take`、`skip`、`distinct` | 控制流过哪些事件 |
| 生命周期 | `defer`、`doFinally`、`usingWhen` | 管理创建、结束、取消 |
| 错误 | `onErrorResume`、`onErrorMap`、`retryWhen` | 错误恢复与转换 |
| 时间 | `timeout`、`delayElements` | 控制时间边界 |
| 调度 | `subscribeOn`、`publishOn` | 切换执行线程 |
| 背压 | `limitRate`、`onBackpressureBuffer` | 控制消费节奏 |

### 3.5 `flatMap`、`concatMap` 和 `switchMap`

```text
flatMap：并发订阅内部流，结果可能乱序
concatMap：前一个内部流完成后才订阅下一个，保证顺序
switchMap：新元素到来时取消上一个内部流
```

本项目里：

- 模型流事件转换为 SSE 事件时，使用 `concatMap`，保证 delta 顺序
- SSE 响应拼接推荐使用 `Flux.concat`，先发 head，再发正文，最后发 done
- 不能用 `flatMap` 把有序对话事件并发打乱

### 3.6 `defer`

```java
Flux.defer(() -> Flux.just("a", "b"))
```

`defer` 的作用不是“延迟几秒”，而是：**把内部流的创建推迟到每次订阅时。**

项目中的用途：

```java
Flux.defer(streamFactory)
```

确保每个订阅拿到独立、新的执行流，而不是在构建链时就提前执行。

---

## 4. Schedulers 与线程切换

### 4.1 Reactor 常用 Scheduler

| Scheduler | 用途 | 本项目的使用 |
| --- | --- | --- |
| `parallel()` | CPU 型、非阻塞任务 | Reactor 内部流处理 |
| `boundedElastic()` | 阻塞任务隔离 | JDBC、文件、ES、工具等 |
| `single()` | 单线程 | 测试或需要单线程顺序的场景 |
| `immediate()` | 当前线程 | 一般不用 |

`boundedElastic` 的核心不是“线程越多越好”，而是：**给阻塞任务一个有界、可复用的弹性池，避免它们占用 event loop。**

### 4.2 `subscribeOn` 和 `publishOn`

```text
subscribeOn：影响订阅发生的位置，也就是上游执行线程
publishOn：影响下游接收 onNext/onComplete 的线程
```

典型项目写法：

```java
private static <T> Mono<T> blocking(Supplier<T> work) {
    return Mono.fromCallable(work::get)
        .subscribeOn(Schedulers.boundedElastic());
}
```

错误写法：

```java
// 错误：JDBC 在订阅之前就执行了
Mono.just(jdbcTemplate.query(...));
```

即使外层再调用 `.subscribeOn(boundedElastic())`，`jdbcTemplate.query` 已经在 event loop 线程执行完了。`Mono.fromCallable` 才是把执行延迟到订阅时。

更隐蔽的错误：

```java
// 仍然可能在 event loop 上同步执行，除非 factory 自己切线程
Mono.defer(() -> Mono.just(jdbcTemplate.query(...)));
```

`defer` 只改变“创建时机”，不自动改变执行线程；阻塞代码仍需要 `fromCallable` + `subscribeOn`，或把阻塞逻辑放到明确线程池。

### 4.3 为什么项目中到处看到 `subscribeOn(boundedElastic)`

Controller 层的典型结构：

```java
@GetMapping
public Mono<OverviewViews.Overview> overview() {
    return Mono.fromCallable(overviewService::snapshot)
        .subscribeOn(Schedulers.boundedElastic());
}
```

对应文件：

- `OverviewController.java`
- `SessionController.java`
- `AnalyticsController.java`
- `EvaluationController.java`
- `ModelController.java`
- `EnvironmentController.java`
- `WorkspaceController.java`

它们背后常常是多条 JDBC/MyBatis 查询。不能因为 Controller 返回 `Mono` 就误以为 JDBC 自动变成非阻塞。

### 4.4 项目中为什么也有 `blockLast()`

搜索代码会看到 `blockLast()`，它并不一定违规，关键是**当前线程是不是 Netty event loop**。

安全场景：

- 在独立 `TaskExecutor` 线程里执行后台任务
- 在调度线程/Workflow 专用线程里串行执行
- 在测试中等待结果
- 在一个明确已经 `subscribeOn(boundedElastic)` 的线程里等待

危险场景：

- 直接写在 WebFlux Controller 方法里
- 直接写在 Netty event loop 的回调里
- 在 `flatMap` 的 event-loop 回调里阻塞

项目中的 `ChatSessionTitleGenerator` 把模型调用放到 `chatTitleExecutor`，`WorkflowEngine` 在专门执行线程阻塞主循环，因此它们和 Netty event loop 不是同一线程模型。

---

## 5. 本项目最重要的流式场景

### 5.1 Chat 的 SSE 主链路

概念流程：

```text
AgentChatController
  -> ChatStreamService.chat(...)
  -> AgentManager.stream(...)
  -> AgentRunCoordinator.execute(...)
  -> ReActAgent / HarnessAgent streamEvents(...)
  -> ChatStreamEvent
  -> SSE
```

项目不是简单把 `AgentManager.stream()` 直接返回给浏览器，而是拆成：

```text
真实 Agent 源流
    │
    ├──> DetachedChatRunRegistry（后台订阅、replay sink）
    │
    └──> 浏览器 HTTP SSE 观察流
```

这样浏览器断开只是取消 SSE observer，不会取消真正的 Agent 执行。

### 5.2 `DetachedChatRunRegistry` 为什么用 replay sink

所在文件：

`agent-platform/md-agent-server/src/main/java/com/md/agentplatform/server/chat/DetachedChatRunRegistry.java`

核心：

```java
Sinks.Many<ChatStreamEvent> sink = Sinks.many().replay().all();
```

含义：

- `Sinks.Many`：一个可以手动发射多个事件的热流
- `replay()`：后来订阅的观察者可以拿到历史事件
- `all()`：保留当前 run 的全部事件

项目通过 `runId` 把 sink 注册到内存 Map，源执行先订阅，HTTP 观察者只是返回 `run.frames`。页面断线后拿 `runId` 重新 attach，就能重放当前 run 的帧。

边界：

- replay 只在当前 Pod 内存中
- 完成后保留约 2 分钟，随后淘汰
- Pod 重启后 replay 丢失
- `all()` 对极长 run 会占用较多内存，因此必须有 TTL/保留策略
- 真正的跨 Pod 重连需要 Redis Stream/Kafka/持久化事件表

### 5.3 `Flux.create` 的作用

`ChatStreamService` 用 `Flux.create(sink -> ...)` 手动桥接：

```text
agentFrames（主执行流） ──┐
progressFrames（进度流） ─┼─> Flux.create 的 sink
toolActionFrames（工具流）┘
sink.complete() 由主 Agent 流完成触发
```

为什么重要：

1. 主 Agent 流是唯一完成信号
2. progress/tool 辅助流是长期开启的 hot stream，不能直接和主流程 `merge`
3. 如果 `merge` 等待辅助流结束，页面可能永远收不到 `done`
4. `sink.onDispose()` 负责取消订阅，避免观察者断开后泄漏

这是 WebFlux 中非常典型的“流生命周期管理”问题。

### 5.4 SSE 为什么不是普通 JSON

REST JSON 一般等待完整结果后一次返回；SSE 是一个持续输送事件的 HTTP 响应：

```text
event: run
data: {...}

event: delta
data: {"text":"正在查询..."}

event: done
data: {"status":"done"}
```

WebFlux 的 `Flux` 天然对应这种持续流：每个 `onNext` 可以变成一个 SSE 帧，`onComplete` 变成流结束，`onError` 发送错误事件。

前端消费时要注意：

- 连接断开要区分“网络断开”和“业务已完成”
- 收到 `done` 后主动关闭/释放处理中状态
- 重连需要带 `runId`、`userId`、会话上下文
- replay 只在保留窗口内可用

### 5.5 取消信号如何传播

```text
浏览器断开 SSE
  -> 响应式 HTTP 订阅取消
  -> ChatStreamService 的 observer 订阅 dispose
  -> DetachedChatRunRegistry 的源订阅仍继续
  -> AgentRunCoordinator 不会被误触发 cancel
```

这是 Chat 的“执行与连接解耦”。

而用户点击“停止”时走的是另一条路：

```text
POST 取消接口
  -> 执行表 status = CANCEL_REQUESTED
  -> AgentRunCoordinator 轮询发现
  -> cancelRequested 回调 -> 中断 Agent
  -> cleanup -> CANCELLED
```

面试时要能区分：

- **浏览器取消订阅**：只是不再看 SSE
- **平台取消执行**：需要显式改变执行状态并通知 owner

---

## 6. 错误处理、超时与收口

### 6.1 `onErrorResume` / `onErrorMap`

```java
flux.onErrorResume(error -> {
    if (isBusinessError(error)) {
        return Flux.just(fallbackEvent());
    }
    return Flux.error(error);
});
```

本项目中的使用场景：

- RAG 流式生成失败时发送 error + done，确保页面收口
- Chat 的 Agent 事件流异常时转成用户可读错误
- Trace/观测辅助流失败时不能让 Agent 主流程失败
- 需要把底层异常映射成 `UserFacingErrors` 的统一文案

注意：`onErrorResume` 不能把“执行失败”静默伪装成成功；要保留错误分类和收口原因。

### 6.2 `doFinally` 和 `usingWhen`

`doFinally`：

```java
flux.doFinally(signal -> cleanup());
```

它适合记录日志、释放简单资源，但它**不等待异步 cleanup**。下游可能已经收到 `onComplete`，清理还在另一个线程执行。

`usingWhen`：

```java
Flux.usingWhen(
    acquire(),
    resource -> run(resource),
    resource -> cleanupDone(resource),
    (resource, error) -> cleanupFailed(resource, error),
    resource -> cleanupCancelled(resource)
)
```

它会等清理 Publisher 完成后再传播终止信号。本项目的 `AgentRunCoordinator` 用这个语义保证：

```text
租约释放
    before
Workflow 下一节点启动
```

这是 WebFlux 生命周期管理比“回调里随便调个 release”更可靠的原因。

### 6.3 超时的层次

项目里至少有三类超时，不能混在一起：

| 层次 | 机制 | 含义 |
| --- | --- | --- |
| 单次模型/流空闲超时 | Reactor `timeout(Duration)` | 一段时间没有新信号就超时 |
| 顶层 Agent 总时长 | `AgentManager.withExecutionDeadline` | 整体任务执行上限 |
| 外部 HTTP/MCP 超时 | 客户端连接/响应/读取超时 | 单个外部请求的限制 |

为什么项目不用 `Flux.timeout(maxExecutionTime)` 做总时长：

- `Flux.timeout` 会在每个新元素到达后重新计时，更接近“空闲超时”
- 一个不断输出 delta 的长任务可能永远不触发它
- 项目用独立 deadline 与执行流竞速，到时间后中断 Agent 并以 `AgentExecutionTimeoutException` 收口

---

## 7. 背压与内存边界

### 7.1 什么是背压

下游消费慢时，通过 `Subscription.request(n)` 告诉上游“我还能接多少”。这避免上游无限制推数据把下游内存打爆。

WebFlux 的 HTTP body、WebClient、Reactor 算子支持背压，但要注意：

- `Sinks.Many` 不是自动等同于有界队列
- `replay().all()` 会保存历史事件
- `Flux.create` 外部回调必须自己处理取消和缓冲
- 业务层若自己建 `ArrayList` 保存所有事件，背压也救不了内存

### 7.2 本项目的内存边界

重点看这些地方：

1. `DetachedChatRunRegistry` 的 replay buffer：按 run 保留，TTL 淘汰
2. `AgentRunCoordinator` 心跳和取消轮询：共享有界调度线程
3. `AgentTraceRegistry`：内存只保留最近 run，历史落 MySQL
4. `ToolResultEviction` / `Compaction`：防工具结果挤爆上下文
5. `AgentManager.withExecutionDeadline`：防长任务无限占用

面试中不是只说“WebFlux 有背压就没有内存问题”，而是要说：**Reactor 提供背压协议，但业务缓存、replay、消息队列仍然必须有界。**

---

## 8. Reactor Context 与 ThreadLocal/MDC

### 8.1 Reactor Context

`Context` 是附加在订阅链上的不可变键值容器：

```java
Mono.just("ok")
    .contextWrite(ctx -> ctx.put("requestId", requestId));
```

下游可以通过 `deferContextual` 读取。它和业务线程的 ThreadLocal 不同：线程切换后不会天然存在。

### 8.2 本项目的 requestId 传播

相关代码：

- `md-observability-webflux-spring-boot-starter` 的 `RequestContextWebFilter`
- `RequestContextAutoConfiguration`
- `MdcTaskDecorator`
- `MdcTaskDecorator` 相关测试

设计目标：

```text
HTTP 入口生成/读取 X-Request-ID
  -> 写入响应头
  -> 写入 Reactor Context
  -> 进入 MDC 日志
  -> 跨 boundedElastic、CompletableFuture、AgentExecutor 传播
```

只把 requestId 放在 `ThreadLocal` 里不够，因为：

- event loop 线程会复用
- boundedElastic 线程会切换
- CompletableFuture 默认线程池没有 MDC
- AgentScope/工具调用可能运行在独立线程

因此项目同时使用：

- Reactor Context
- `Hooks.enableAutomaticContextPropagation()`（在项目配置中启用）
- `MdcTaskDecorator` 为 TaskExecutor 任务复制 MDC
- 业务 Trace 自己的 requestId/traceId/runId 字段

面试时可以说：

> 响应式系统的日志关联不能依赖 ThreadLocal，必须显式跨线程传播；Reactor Context 负责响应式链，MDC TaskDecorator 负责显式线程池和 `CompletableFuture`，Trace 事实表负责持久化查询。

---

## 9. 本项目的阻塞边界

### 9.1 允许阻塞的层次

```text
Netty EventLoop
  禁止：JDBC、ES、文件 IO、Thread.sleep、OkHttp 同步调用

boundedElastic
  允许：MyBatis/JDBC、ES 客户端、文件读取、部分阻塞工具

专用业务线程池
  允许：Workflow 同步循环、Chat title、RAG ingestion、Agent 执行

AgentScope/Model SDK
  通常是异步 Reactor 流，但内部也可能有工具线程
```

### 9.2 看代码时的判断方法

看到 Controller：

```java
return Mono.fromCallable(service::query)
    .subscribeOn(Schedulers.boundedElastic());
```

问自己：

1. `service.query` 是否阻塞？
2. 如果是，是否一定在 `boundedElastic` 上执行？
3. `service.query` 是否在 `fromCallable` 的 lambda 内，而不是提前调用？
4. 如果抛异常，是否通过 Reactor `onError` 进入统一异常处理？
5. 下游返回的 `Mono` 有没有被某个 `block()` 消耗在 event loop 上？

看到 `Flux` 组合：

1. 完成信号由哪个流决定？
2. 是否有永远不结束的 hot stream 被 `merge` 进主流程？
3. 下游取消时，哪些订阅会被 dispose？
4. 异常是否会终止主流程，还是只终止观测旁路？

---

## 10. 本项目的代码阅读路线

按下面顺序读，基本能把 WebFlux 在项目里的真实用法串起来：

| 顺序 | 文件 | 重点 |
| --- | --- | --- |
| 1 | `md-agent-bootstrap/.../controller/overview/OverviewController.java` | `Mono.fromCallable + boundedElastic` 最小模板 |
| 2 | `md-agent-bootstrap/.../controller/session/SessionController.java` | 阻塞查询如何包装，控制器异常如何进入 `onError` |
| 3 | `md-agent-server/.../runtime/AgentRunCoordinator.java` | `Mono.fromCallable`、`Flux.defer`、`usingWhen`、心跳/取消清理 |
| 4 | `md-agent-server/.../chat/DetachedChatRunRegistry.java` | `Sinks.many().replay().all()`、TTL、dispose、身份隔离 |
| 5 | `md-agent-server/.../chat/ChatStreamService.java` | `Flux.create`、`concatWith`、主流程/辅助流分离、终止收口 |
| 6 | `md-agent-server/.../agent/AgentManager.java` | 执行流包装、中断传播、总 deadline |
| 7 | `md-agent-server/.../service/impl/RagAnswerServiceImpl.java` | `Mono.fromCallable().flatMapMany`、`Flux.concat`、`timeout`、`onErrorResume` |
| 8 | `md-observability-webflux-spring-boot-starter/.../RequestContextWebFilter.java` | Reactor Context + MDC + requestId |
| 9 | `md-gateway/...` | WebFlux 路由、过滤器、转发和响应式客户端 |

辅助理解：

```text
AgentChatController
  看看 HTTP 层怎样把 Service 的 Flux 转成 SSE

ChatMessageArchiveService / AgentStateAdminService
  看看“业务线程执行阻塞 JDBC，但控制器必须套 boundedElastic”
```

---

## 11. 常见误区与排错清单

### 误区 1：返回 `Mono` 就代表非阻塞

错误：

```java
Mono.just(jdbcTemplate.query(...));
```

这是先阻塞执行，再包装结果。

正确：

```java
Mono.fromCallable(() -> jdbcTemplate.query(...))
    .subscribeOn(Schedulers.boundedElastic());
```

### 误区 2：在 event loop 直接调用 `.block()`

错误：

```java
@GetMapping
public Data get() {
    return Flux.from(service.stream()).blockLast();
}
```

这会在 WebFlux 非阻塞线程上抛阻塞异常，或者直接卡死 event loop。

如果确实需要同步等待，应该把等待放在专用阻塞线程里，并明确所有权边界。

### 误区 3：把所有流都 `merge`

```java
Flux.merge(agentMain, progress, toolAction);
```

如果 `progress` 或 `toolAction` 永远不 complete，主流程即使完成也不会结束。项目修复后的原则是：

```text
主 Agent 流 = 唯一完成信号
辅助进度流 = 只转发，不参与终止条件
```

### 误区 4：取消浏览器连接等于取消 Agent

只有显式取消接口和 coordinator 轮询才改变执行状态。SSE 断开在 detached Chat 模式只是观察者离开，后台 run 继续。

### 误区 5：把 `timeout()` 当总时长

Reactor `timeout` 更接近“两个信号之间的空闲超时”。总任务时间必须有独立 deadline（项目里是 `Mono.delay` 和执行流竞速）。

### 误区 6：忽视 replay 的内存增长

`replay().all()` 保存全部帧。必须有 TTL、最大 run 数、淘汰机制；长对话和大工具输出要考虑输出裁剪。

### 误区 7：ThreadLocal 直接跨线程使用

event loop、boundedElastic、CompletableFuture 和工具线程不是同一线程。必须使用 Reactor Context + MDC 传播。

---

## 12. 面试问答：WebFlux 在本项目中怎么答

### Q1：为什么这个项目用 WebFlux？

因为 Agent 平台存在大量长连接、流式模型输出、SSE、异步工具和后台任务。WebFlux 适合：

- Chat SSE 持续推送
- 模型 token/事件流
- 断线观察和重连
- 非阻塞网关转发
- 结合 Reactor 生命周期管理取消、超时和资源清理

同时要诚实说：

> 当前 JDBC 仍是阻塞的，所以项目是“WebFlux 入口 + 阻塞业务隔离到 boundedElastic”的混合模型，不是纯 R2DBC 全响应式。

### Q2：WebFlux 和 WebMVC 最大区别？

WebMVC 通常 thread-per-request，阻塞等待占线程；WebFlux 以少量 event loop 处理信号，通过 Reactor 链调度，不要把阻塞操作放 event loop。

### Q3：`Mono.fromCallable` 和 `Mono.just` 有什么区别？

`Mono.just(value)` 的 value 在构造时已求值；`Mono.fromCallable(() -> value)` 只有订阅时才调用 lambda，因此可以把阻塞逻辑放到 `boundedElastic`。

### Q4：`subscribeOn` 和 `publishOn`？

`subscribeOn` 决定上游订阅/执行从哪个线程开始；`publishOn` 改变下游接收信号的线程。项目常见的阻塞查询是在 `Mono.fromCallable(...).subscribeOn(boundedElastic())`。

### Q5：`flush`、背景进度和主流程为什么不能直接 merge？

因为辅助流可能是长生命周期的 hot stream。`merge` 会等所有源都 complete，导致主 Agent 已完成但 SSE 不收口。项目用主 Agent 流作为唯一完成信号，进度流只转发，`Flux.create` 的 `onDispose` 负责释放。

### Q6：`usingWhen` 为什么比 `doFinally` 适合释放租约？

`doFinally` 不等待异步清理完成；`usingWhen` 等 `cleanup` Publisher 完成后再传播完成/错误/取消信号，保证工作流下一节点不会在锁释放前启动。

### Q7：为什么页面刷新后能恢复 Chat？

因为 `DetachedChatRunRegistry` 的 replay sink 保存了当前 run 的事件，页面拿 runId 重新 attach；runId 和 userId 做归属校验。replay 只在当前 Pod 内存和 TTL 内有效，Pod 重启或多 Pod 需要共享事件存储。

### Q8：为什么浏览器断开不取消 Agent？

Chat 把 HTTP SSE observer 和 Agent source 订阅拆开了。observer 断开只释放观察者；真正取消必须改变执行状态，由 coordinator 轮询后中断 owner。

### Q9：Reactor 的超时为什么不能直接做 Agent 总超时？

`timeout(Duration)` 是信号间隔超时，持续输出的流可能不断重置计时。项目增加独立 deadline，和执行流竞速，超时后中断 Agent 并以明确异常收口。

### Q10：Reactor 怎么传播 requestId？

入口写入 Reactor Context/MDC/响应头；自动 context propagation 和 `MdcTaskDecorator` 负责跨响应式链及线程池；业务 trace 事实表持久化 requestId/traceId/runId。

### Q11：为什么 Data/Agent 接口都要 `subscribeOn(boundedElastic)`？

因为底层是阻塞 JDBC；虽然 Controller 返回 `Mono`，不切线程仍会在 Netty event loop 执行。统一的 `blocking()` helper 把查询包进 `fromCallable` 并切到弹性线程池。

### Q12：WebFlux 有没有背压？项目里还需要担心 OOM 吗？

有 Reactive Streams 背压，但业务自己创建的 replay sink、List、缓存和长流如果不设上限仍会 OOM。背压不是内存治理的替代品。

### Q13：为什么 `Flux.defer` 在项目里常见？

它把流创建延迟到每次订阅，避免构建链时提前执行或共享错误状态。AgentRunCoordinator 用 `Flux.defer(streamFactory)` 确保每次执行独立。

### Q14：`flatMap` 和 `concatMap` 怎么选？

需要保持顺序时用 `concatMap`，如模型 delta、工具事件和 SSE；不要求顺序且允许并发时用 `flatMap`，但要限制并发度并考虑结果顺序和资源消耗。

### Q15：`Sinks.Many` 的三种策略有什么区别？

- `unicast`：单订阅者
- `multicast`：广播给当前订阅者，通常不 replay
- `replay`：缓存历史事件给后来订阅者

项目为了页面重连可拿到当前 run 事件，使用 `replay().all()`，并用 TTL/身份校验控制生命周期。

### Q16：WebFlux 里一个任务异常后，流还会继续吗？

默认 `onError` 会终止该 Publisher 链，之后不会再收到 `onNext`。需要局部恢复时用 `onErrorResume`；要区分主流程错误和辅助观测流错误，不能把主流程错误吞掉。

### Q17：`Flux.create` 和 `Sinks.Many` 怎么选？

`Flux.create` 适合把一个或多个外部回调整合成单个订阅流，支持 `sink.onDispose` 做清理；`Sinks.Many` 适合需要多订阅者或对外暴露热流的场景。项目 Chat 两者都用在“桥接外部流”和“后台重放”上。

### Q18：为什么线程池里调用 `blockLast` 也可能有问题？

即使不在 event loop，也会占用该线程；如果线程池小、任务长，仍会造成饥饿。必须确保线程池大小、排队、超时和取消传播有边界，不能用它来规避整个系统的异步设计。

---

## 13. 快速掌握计划

### 必学 P0（面试和改代码前必须会）

1. WebFlux 与 WebMVC 的线程模型差异
2. `Mono` / `Flux`、冷流/热流、懒执行
3. `fromCallable`、`defer`、`subscribeOn(boundedElastic)`
4. `map`、`flatMap`、`concatMap`、`concat`、`merge`
5. `Sinks.many().replay().all()` 与 SSE 重连
6. `usingWhen` 与取消/清理
7. `timeout` 与总 deadline 的区别
8. 项目里的阻塞 JDBC 边界

### 进阶 P1（能回答追问）

1. `publishOn` 与 `subscribeOn` 的真正区别
2. Reactor Context 与 ThreadLocal/MDC
3. `Flux.create` 的 `onDispose` 与背压
4. `onErrorResume` / `onErrorMap` 的错误分类
5. Reactor Netty、WebClient、连接池和 HTTP/1.1
6. traceId/requestId 跨线程传播

### 不必优先学 P2

- Reactor 源码调度实现
- 冷门算子的大全集
- R2DBC 全栈改造
- 自定义背压协议
- Reactive Streams 所有 SPI 细节

### 推荐用时

```text
第 1 段 2 小时：读第 1～4 节 + 写几个 Mono/Flux 小例子
第 2 段 2 小时：读 AgentRunCoordinator / DetachedChatRunRegistry
第 3 段 2 小时：读 ChatStreamService / AgentManager / RAG 流
第 4 段 1 小时：背第 12 节问答，尝试画线程切换图

总计约 6～8 小时可以形成可面试、可排错的 WebFlux 认知。
```

---

## 14. 最后一页速记

```text
WebFlux 不是“所有代码自动非阻塞”
  = Netty event loop
  + Reactor Publisher
  + 阻塞任务切换 boundedElastic
  + 生命周期/取消/背压

Mono = 0/1
Flux = 0..N
无订阅 = 无执行

阻塞代码：
  Mono.fromCallable(() -> jdbc.query(...))
      .subscribeOn(Schedulers.boundedElastic())

生命周期：
  usingWhen 等 cleanup 完成
  再传播完成/错误/取消

Chat：
  source -> replay Sinks -> SSE observer
  浏览器断开 != 取消 Agent
  用户取消 -> DB CANCEL_REQUESTED -> coordinator 轮询 -> interrupt

SSE：
  主 Agent 流是唯一完成信号
  辅助进度流只转发，不能 merge 成终止条件

Context：
  Reactor Context + MDC TaskDecorator 跨线程传播 requestId

面试一句话：
  本项目用 WebFlux 承载流式 Agent 执行和 SSE，把阻塞 JDBC 明确隔离到
  boundedElastic；通过 usingWhen、Sinks replay、取消轮询和主流程唯一收口，
  解决长任务在断线、取消、异常和完成时的生命周期一致性问题。
```

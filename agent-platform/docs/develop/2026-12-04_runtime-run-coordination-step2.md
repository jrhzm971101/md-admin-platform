# 运行时执行协调 Step 2

> 日期：2026-12-04
> 范围：同会话串行化、owner 租约、心跳续租、异常 / 取消收尾
> 前置：`md_agent_run_execution` 状态机（2026-12-04）

## 1. 这次解决了什么问题

| 问题 | 原风险 | 本步处理 |
| --- | --- | --- |
| 同会话并发 | 两次请求同时修改同一份 Agent 状态，后写覆盖先写 | 用 MySQL 唯一键保证同一 `(agent,user,session)` 最多一个活跃 run |
| 跨副本失效 | JVM 内锁只能限制单实例 | 活跃会话键落库，所有副本服从同一约束 |
| 进程异常退出 | 会话可能永久显示为执行中，后续请求无法继续 | owner 心跳停止后，过期租约可被原子回收为 `ORPHANED` |
| 异常或断连 | 执行结束但没有清理执行状态 | `usingWhen` 等待数据库收尾完成后再向调用方传播结束信号 |
| 入口不一致 | 页面对话走协调器，渠道、工作流、定时任务或官方 Gateway 绕过 | 在 `AgentManager.stream` 和官方 `Gateway` 两层统一接入 |
| 失败不可判断 | 并发冲突与普通异常混在一起 | 明确返回 `RUN_IN_PROGRESS`，携带活跃 runId、状态和 owner |

最终语义：

- 同一会话同时只能运行一个任务；
- 正常完成、异常和下游取消都会释放会话；
- owner 失联后不会永久占用会话；
- 流结束前租约已经完成收尾，工作流连续节点不会被误判为“仍在执行”。

## 2. 执行流程图

```mermaid
flowchart TD
    subgraph ENTRY["统一入口"]
        A1[页面对话]
        A2[企微 / 飞书 BOT]
        A3[工作流 Agent 节点]
        A4[XXL-JOB 日报]
        A5[官方 Gateway<br/>GitLab / DingTalk 等]
    end

    A1 --> C
    A2 --> C
    A3 --> C
    A4 --> C
    A5 --> C

    subgraph COORD["AgentRunCoordinator 执行协调"]
        C[生成 runId<br/>确定 agent + userId + sessionId]
        C --> D[计算会话唯一键<br/>sha256 agent / user / session]
        D --> E[抢占 MySQL 活跃租约]
        E --> F{唯一键冲突?}

        F -->|否| RUN[状态 RUNNING<br/>开始执行 Agent]
        F -->|是| G[读取当前活跃 run]
        G --> H{租约是否过期?}

        H -->|未过期| BUSY[拒绝执行<br/>RUN_IN_PROGRESS<br/>返回活跃 runId / owner]
        H -->|已过期| RECLAIM[原子回收旧 run<br/>RUNNING → ORPHANED<br/>CANCEL_REQUESTED → CANCELLED]
        RECLAIM --> E

        RUN --> HB[定时心跳续租]
        RUN --> STREAM[接收 Agent 事件流]
        HB -. 续租失败 .-> LOST[确认失去租约<br/>interrupt 本地 Agent]

        STREAM --> END{流如何结束?}
        END -->|正常完成| DONE[状态 DONE]
        END -->|异常| FAILED[状态 FAILED<br/>记录 errorCode / errorMessage]
        END -->|下游取消或断连| CANCELLED[状态 CANCELLED<br/>记录取消原因]

        DONE --> RELEASE[清空 active_session_key<br/>释放会话租约]
        FAILED --> RELEASE
        CANCELLED --> RELEASE

        RELEASE --> NEXT[同会话下一轮可以开始]
    end

    BUSY --> OUT1[避免同会话并发<br/>防止状态相互覆盖]
    RECLAIM --> OUT2[避免 Pod 崩溃后会话永久锁死]
    RELEASE --> OUT3[避免异常或取消后残留 RUNNING]
    A5 --> OUT4[避免官方回调通道绕过平台规则]

    subgraph OUTCOME["主要结果"]
        OUT1
        OUT2
        OUT3
        OUT4
    end
```

## 3. 核心设计

### 3.1 活跃会话唯一键

`md_agent_run_execution` 使用：

- `session_hash`：永久保存 `(agentName, userId, sessionId)` 的 SHA-256；
- `active_session_key`：活跃时等于 `session_hash`，终态时置为 `NULL`；
- `uk_active_session(active_session_key)`：保证最多一个活跃 run；
- MySQL 唯一索引允许多个 `NULL`，因此同一会话可以保留多条终态历史。

并发请求不依赖进程内锁，而由数据库唯一键裁决。

### 3.2 先收尾，再结束流

协调器使用 Reactor `usingWhen`：

```text
正常完成 -> 写 DONE      -> 清空活跃键 -> 向调用方 onComplete
执行异常 -> 写 FAILED    -> 清空活跃键 -> 向调用方 onError
下游取消 -> 写 CANCELLED -> 清空活跃键 -> 向调用方 cancel
```

这比只在 `doFinally` 中异步清理更严格。`blockLast()` 或 SSE 收到结束信号时，
租约已经处于终态，紧随其后的下一轮或工作流下一节点不会被旧租约阻塞。

### 3.3 心跳与过期回收

- 默认租约 30 秒；
- 默认心跳 10 秒；
- 心跳间隔不超过租约时长的一半；
- 偶发心跳失败只记录日志，下一次心跳仍可恢复；
- 续租返回 0 表示记录已终态、活跃键已清空或 owner 已变化，此时中断本地 Agent；
- 进程被 kill 后，新请求在租约过期时回收旧 run 并重新抢占。

### 3.4 状态机

```text
RUNNING          -> WAITING_APPROVAL | CANCEL_REQUESTED | DONE | FAILED | ORPHANED
WAITING_APPROVAL -> RUNNING | CANCEL_REQUESTED | DONE | FAILED | ORPHANED
CANCEL_REQUESTED -> CANCELLED | DONE | FAILED
DONE | FAILED | CANCELLED | ORPHANED 为终态
```

本步补充允许 `WAITING_APPROVAL -> ORPHANED`：审批等待期间如果 owner 进程消失，
必须能够把遗留 run 收口，而不是永久占用会话。

## 4. 入口覆盖

| 入口 | 接入位置 | 说明 |
| --- | --- | --- |
| 页面对话 | `AgentManager.stream` | 对话和确认恢复都经过该入口 |
| 企微 / 飞书 BOT | `AgentManager.stream` | 原有回复渲染器无需重复实现租约 |
| 工作流 Agent 节点 | `AgentManager.stream` | 节点结束前租约已释放 |
| XXL-JOB 日报 | `AgentManager.stream` | 从直接 `ReActAgent.call` 改为统一事件流 |
| 官方 Gateway | `CoordinatedGateway` | GitLab、DingTalk 等回调通道不再绕过平台规则 |

官方 Gateway 使用 `MsgContext.canonicalKey()` 作为稳定会话键，使用
`MsgContext.extra["agentId"]` 选择 Agent；缺失时回落到主 Agent，与官方路由一致。

子 Agent 不单独抢租约：子 Agent 属于父 run 的调用树，父 run 已持有整次执行的会话租约。

## 5. 本地代码变更

### 5.1 新增

| 文件 | 作用 |
| --- | --- |
| `md-agent-server/.../server/runtime/AgentRunCoordinator.java` | Flux / Mono 统一协调、心跳、收尾、租约丢失中断 |
| `md-agent-server/.../server/runtime/AgentRunExecutionStore.java` | 执行状态持久化边界 |
| `md-agent-server/.../server/runtime/MyBatisAgentRunExecutionStore.java` | 唯一键抢占、过期回收、终态条件更新 |
| `md-agent-server/.../server/runtime/RunAlreadyActiveException.java` | `RUN_IN_PROGRESS` 冲突及活跃 run 信息 |
| `md-agent-server/.../server/runtime/AgentInstanceId.java` | 进程级 owner 实例标识 |
| `md-agent-server/.../server/channel/CoordinatedGateway.java` | 官方回调 Gateway 协调装饰器 |
| `AgentRunCoordinatorTest.java` | 串行化、完成、异常、取消、Mono 收口测试 |
| `MyBatisAgentRunExecutionStoreTest.java` | 竞争、过期回收、owner 和乐观锁测试 |
| `CoordinatedGatewayTest.java` | 官方 Gateway 接入与 runId 透传测试 |

### 5.2 修改

| 文件 | 修改内容 |
| --- | --- |
| `AgentManager.java` | `stream` 外层接入协调器；租约丢失时中断本地 Agent |
| `AgentGatewayRuntime.java` | 对通道暴露协调后的 Gateway |
| `DailyReportSendWxJob.java` | 从直接 Agent 调用改为统一 `AgentManager.stream` |
| `AgentPlatformProperties.java` | 增加 `instance-id`、租约与心跳配置 |
| `AgentRunExecutionMapper.java` | 增加活跃查询、续租、终态更新、过期回收 SQL |
| `AgentRunExecutionStatus.java` | 增加 `WAITING_APPROVAL -> ORPHANED` |
| `application.example.yml` | 增加租约和心跳配置示例 |
| `DailyReportSendWxJobTest.java` | 适配统一入口 |
| `AgentGatewayRuntimeTest.java` | 适配协调 Gateway 依赖 |

## 6. 配置

```yaml
agent-platform:
  instance-id: ${AGENT_INSTANCE_ID:}
  run-lease-ms: ${RUN_LEASE_MS:30000}
  run-heartbeat-ms: ${RUN_HEARTBEAT_MS:10000}
```

- `instance-id` 留空时自动生成 `hostname-pid-random`；
- 每次进程重启 owner 身份都会变化，旧租约只能通过过期回收处理；
- 多环境如果已有稳定实例编号，建议显式设置，便于排查。

## 7. 数据库部署

状态机表 `md_agent_run_execution` 是运行前置条件。既有环境需执行：

```bash
mysql -h <host> -P <port> -u <user> -p md-agent-platform \
  < runtime-execution-schema-2026-12-04.sql
```

全新环境执行 `init.sql` 即可。

## 8. 测试

定向测试：

```text
AgentRunExecutionStateMachineTest   14 passed
AgentRunCoordinatorTest              6 passed
MyBatisAgentRunExecutionStoreTest    5 passed
CoordinatedGatewayTest               1 passed
AgentGatewayRuntimeTest              3 passed
DailyReportSendWxJobTest             6 passed
```

合计 35 个用例通过。

覆盖场景：

- 第一轮活跃时，第二轮返回 `RUN_IN_PROGRESS`；
- 第一轮完成后，同会话可以立即开始下一轮；
- 正常完成、异常和下游取消均释放租约；
- Mono 调用不会被误收口为 `CANCELLED`；
- 过期租约被原子回收；
- owner 不匹配或乐观锁失败不覆盖终态；
- 官方 Gateway 使用同一租约并透传平台 runId。

全量测试还发现 7 个既有 / 环境相关问题，与本次租约改动无关：

- 工具组成员断言 1 个；
- Harness 会话文件断言 1 个；
- 本地 Agent 定义找不到 `workspace/agents` 5 个。

## 9. 当前边界与下一步

本步完成的是执行协调底座，以下能力仍属于后续步骤：

- 页面对话冲突目前通过 SSE error 帧表达 `RUN_IN_PROGRESS`；HTTP 409 和前端“会话忙”交互待补；
- 显式停止已在 [`2026-12-04_runtime-cancellation-step3.md`](2026-12-04_runtime-cancellation-step3.md) 接通；
- 审批挂起仍是进程内存储，跨副本 / 重启恢复属于审批持久化步骤；
- `definition_revision` 当前留空，尚未绑定 Agent 配置版本；
- K8s 仍为单副本，多副本真实压测前仍需完成工作区共享存储治理。

显式停止闭环（已在 Step 3 完成）：

1. 持久化 `CANCEL_REQUESTED`；
2. 增加取消 API；
3. owner 发现取消后调用框架 `interrupt(userId, sessionId)`；
4. 5 秒内收口为 `CANCELLED`；
5. 前端增加停止按钮和“正在停止”状态。

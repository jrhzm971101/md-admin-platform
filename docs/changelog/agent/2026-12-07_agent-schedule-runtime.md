# Agent 定时任务模块（2026-12-07）

## 目标

用平台页面和 Agent 对话两个入口维护同一份定时任务：

```text
平台页面 -> ScheduleController ─┐
                               ├-> ScheduleAdminService -> MySQL
Agent Tool -> agent-schedule-* ┘
                                      │
                                      └-> Quartz 集群 Trigger
                                             │
                                             ▼
                              PlatformAgentQuartzJob
                                             │
                                             ▼
                                  AgentManager.stream
```

页面和 Agent 工具都不直接创建 `ReActAgent`。Quartz Job 只保存 `scheduleKey`，
每次触发都从数据库读取最新定义，再调用平台统一的 Agent 执行入口，因此保留
Harness、权限、Skills、MCP、Sandbox、StateStore 和执行链路。

## 为什么不用官方 AgentQuartzJob 直接执行

当前发布的 `agentscope-extensions-scheduler-quartz:2.1.0-BETA1` 中，
`BaseScheduleAgentTask` 固定创建独立 `ReActAgent`，没有平台 AgentManager、
RuntimeContext、权限规则和 Trace。它适合简单定时 Agent，不适合本平台已经治理的
Agent。

本模块复用了 AgentScope scheduler-common 的 `ScheduleConfig` / `ScheduleMode`，
Quartz 只负责 Trigger。后续官方若支持 `AgentFactory`，可以替换执行适配层而无需
修改 API、数据库和页面。

## 数据表

- `md_agent_schedule`：任务定义、触发规则、运行状态和下次触发时间。
- `md_agent_schedule_run`：每次计划/手工触发的执行记录，关联 `trace_run_id`。
- `QRTZ_*`：仅在 `spring.quartz.job-store-type=jdbc` 的生产环境使用。

增量脚本：

- `schedule-schema-2026-12-07.sql`
- `quartz-schema-2026-12-07.sql`

## 执行语义

- Cron、固定频率、固定延迟。
- `DO_NOTHING` / `FIRE_ONCE` 错过的触发策略。
- `SKIP` / `PARALLEL` 并发策略。
- `PER_RUN` / `SAME_DAY` / `STABLE` 会话策略。
- 单次执行超时。
- 需要人工确认的工具调用按 `APPROVAL_REQUIRED` 终止，不无限占用 Quartz 线程。
- 固定延迟任务在每次执行结束后重新排下一次。
- 应用启动时先把数据库中的启用任务重新注册，再启动 Quartz。

## Agent 工具

`AgentScheduleTool` 提供：

- `agent-schedule-list`
- `agent-schedule-validate`
- `agent-schedule-create`
- `agent-schedule-control`

工具的 actor 和当前 Agent 来自 RuntimeContext，不允许模型伪造归属。需要允许 Agent
通过对话创建任务时，在「工具」页面把 `AgentScheduleTool` 绑定给目标 Agent，并在
权限规则中将写工具设置为 `ASK`。

## 前端

- `/schedules`：任务列表、筛选、创建、暂停/恢复、立即执行、删除。
- `/schedules/:scheduleKey`：任务配置、未来触发时间、运行历史和执行链路入口。

## 生产配置

```yaml
spring:
  quartz:
    auto-startup: false
    job-store-type: jdbc
    jdbc:
      initialize-schema: never
    properties:
      org.quartz.scheduler.instanceId: AUTO
      org.quartz.jobStore.isClustered: true
      org.quartz.jobStore.clusterCheckinInterval: 10000
      org.quartz.threadPool.threadCount: 4
```

首次部署先执行 `quartz-schema-2026-12-07.sql`。本地默认使用内存 JobStore，
不需要初始化 Quartz 表。

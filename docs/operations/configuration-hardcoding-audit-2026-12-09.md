# 工作区、状态与运行参数配置化审计

> 审计日期：2026-12-09  
> 范围：`agent-platform` 后端主链路、管理面、工具层、渠道层与运行观测。  
> 配置前缀：`agent-platform.runtime`。  
> 配置样例：[application.example.yml](../../agent-platform/md-agent-bootstrap/src/main/resources/application.example.yml)

## 1. 设计原则

本次没有把源码中的所有数字机械地搬进 YAML，而是按语义分成三类：

| 类型 | 判断标准 | 处理方式 |
| --- | --- | --- |
| 可运维参数 | 会随环境、机器规格、数据规模、供应商 SLA 或页面体验调整 | 移入 `agent-platform.runtime` |
| 业务与协议不变量 | HTTP 方法、MIME、表名、状态枚举、供应商协议字段、消息类型 | 保留代码常量 |
| 安全与兼容边界 | 路径穿越防护、表名白名单、数据库标识符长度、供应商消息大小硬限制、API 分页绝对上限 | 保留代码，配置只能收紧，不能突破 |

配置在 Spring 启动时完成绑定，并由 `PlatformRuntimeProperties#validate()` 做正数、时长和线程池关系校验。错误配置会启动失败，而不是等到第一次对话或工具调用才暴露。

## 2. 已配置化的能力

### 2.1 工作区与状态

| 配置组 | 能力 |
| --- | --- |
| `runtime.workspace` | 管理面读写上限、Sandbox 运行态读取上限、TOS 配置文件上限、diff 行数、逻辑路径长度、版本列表分页 |
| `runtime.state` | 原始状态读取上限、消息回放条数和字段长度、详情预览、任务和工具组数量、状态页分页 |
| `runtime.environment` | 环境目录单个配置值最大字符数 |

关键原则：

1. 工作区正文仍不在 MySQL；本地落盘，Sandbox 配置正文落 TOS，会话快照落 TOS。
2. `MEMORY.md`、`memory/**` 是框架运行态产物，继续只读。
3. 状态正文仍由 AgentState/MySQL 保存，管理页只读取和删除，不支持直接编辑内部 JSON。
4. TOS 会话快照排除规则由 `agent-platform.sandbox.snapshot.exclude-paths` 控制。

### 2.2 上下文与记忆

| 配置组 | 能力 |
| --- | --- |
| `agent-platform.context.react` | 窗口预算比例、回退 Token、工具结果上限、保留消息数、紧急裁剪参数 |
| `agent-platform.context.memory` | HARNESS 默认记忆 Flush 间隔 |
| `runtime.chat` | 工具确认请求有效期 |

Agent 自身的 `CUSTOM` 配置仍优先于平台默认值。历史 run 保存当次策略，不随当前配置回写。

### 2.3 MCP、模型、概览与异步

| 配置组 | 能力 |
| --- | --- |
| `runtime.mcp` | 数据库 MCP 和无状态 HTTP MCP 默认超时 |
| `runtime.model` | 用量统计窗口、模型探测超时、连接超时 |
| `runtime.overview` | 最近运行、最近变更、「需要关注」、失败 Agent、闲置窗口 |
| `runtime.async` | Agent 异步线程池核心数、最大线程数、队列容量 |

### 2.4 链路观测

| 配置组 | 能力 |
| --- | --- |
| `runtime.agent` | Agent 装配兜底超时 |
| `runtime.trace` | 文本、参数、标签摘要长度；归档轮询与关停刷盘；SSE 唤醒缓冲；run 查询硬上限 |

链路页继续展示当次真实值，配置变化只影响后续 run。

### 2.5 定时任务

| 配置组 | 能力 |
| --- | --- |
| `runtime.schedule` | 默认超时、最小间隔、单用户/单 Agent 配额、输出预览长度 |

### 2.6 工具返回边界

| 配置组 | 能力 |
| --- | --- |
| `runtime.tools.mysql` | 行数默认值/硬上限、查询超时、连接与 socket 超时 |
| `runtime.tools.git` | log、show-commit、show-diff 的条数、页数、字符数 |
| `runtime.tools.gitlab` | 分页、提交、事件、MR、流水线、diff 和 token 缓存 |
| `runtime.tools.skywalking` | timeline、慢 span、外部调用、SQL、错误和堆栈长度 |
| `runtime.tools.grafana` | 查询表达式、序列、数据点、发现项、看板告警限制 |
| `runtime.tools.nacos` | 请求/发布超时、Token TTL、配置列表分页与总量 |
| `runtime.tools.workday` | 节假日接口地址、超时、User-Agent |

MySQL 和 GitLab 的“硬上限”可由配置文件调低，但工具执行时仍会再次夹紧；调用参数不能突破配置值。数据库表名、SQL 管理语句黑名单、路径守卫、供应商单条消息大小限制等安全边界不进入配置。

### 2.7 渠道运行参数

| 配置组 | 能力 |
| --- | --- |
| `runtime.messaging.wecom-bot` | WS 地址、连接/响应超时、重试、心跳、Pong 超时、退避、健康快照延迟、日志与思考内容长度、图片下载超时 |

企微协议命令、消息类型、AES 解密格式和供应商单条消息 4096 字节限制仍保留代码常量。

## 3. 保留在代码中的硬编码

| 位置 | 常量 | 保留原因 |
| --- | --- | --- |
| `WorkspacePathGuard` | 路径段长度、段数、隐藏路径和受管目录 | 越权访问与跨平台文件名安全 |
| `PageQuery`、部分 Admin Service | API 默认/最大页大小 | HTTP 契约和响应体保护 |
| `AgentSessionAdminService` | 单会话回放 200 条 | 页面响应体硬边界；如需更多应使用分页接口 |
| `MysqlSandboxExecutionGuard` | 锁键 191 字符 | MySQL 索引长度硬约束 |
| `TraceRunIdGenerator` | 最大 64、随机段长度 | ID 格式与前后端兼容契约 |
| `WorkWxWebhookSendTool` | 4096 字节 | 企业微信协议硬限制 |
| `WorkWxWsClient` | 命令名、消息类型 | 企业微信协议字段 |
| `ScheduleConstants` | 任务组、前缀、模式、状态枚举 | 持久化词表和 Quartz 兼容 |
| `AgentStateAdminService` | `agent_state`、索引 0、表名白名单 | 框架状态格式与 SQL 注入防护 |
| `ConfigurableAgentBuilder`、`AgentStateAdminService` | MySQL 标识符规则 | 数据库与安全边界 |

这些值如果开放配置，带来的主要风险是安全边界失效或历史数据不可解释，而不是运维灵活性。

## 4. 配置调整建议

| 场景 | 建议 |
| --- | --- |
| 工作区大文件审查 | 先提高 `workspace.admin-read-chars`，不要直接取消上限 |
| Sandbox 快照成本过高 | 在 `sandbox.snapshot.exclude-paths` 增加构建产物目录，保留受管配置固定排除项 |
| 长上下文业务 | 优先调 Agent 的 CUSTOM 预算；只有平台默认策略才调 `context.react` |
| MySQL 报表返回不足 | 提高 `tools.mysql.default-rows`，硬上限仍建议不超过 5000 |
| GitLab 大仓库 | 提高 read timeout 与 maxPages，但优先用 path/时间窗过滤 |
| 高并发企微 | 先调 `runtime.async` 与连接池规格，再调渠道重试次数；避免多副本同时无限重试 |
| 大状态排障 | 临时提高 `runtime.state.raw-read-bytes`，不建议常态化放开 |

## 5. 验收

1. `application.example.yml` 中存在全部 `agent-platform.runtime` 配置项。
2. 修改任一配置并重启后，管理页、链路或工具结果中的限制随之变化。
3. 将核心数设为 0、超时设为 0，或让 core pool 大于 max pool，应用必须启动失败并给出具体配置键。
4. 调用工具时传入超过配置硬上限的 `maxRows`、`maxCount`、`maxFiles`，结果仍被夹紧。
5. 工作区路径穿越、隐藏路径、系统文件访问仍被拒绝。
6. `AGENTS.md`、`tools.json`、`subagents/`、`knowledge/`、`.workspace-config-revision` 仍固定排除于会话快照。

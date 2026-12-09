# 上下文状态与工作区存储机制速览

> 目标：快速理解并记住本次 Agent 上下文状态与工作区存储的改动、能力和核心机制。
> 关联文档：[上下文管理机制与原理](context-management.md)

## 1. 一句话理解

```text
状态存储解决“模型这一轮记得什么”；
工作区存储解决“Agent 能看见和修改哪些文件”。

State：REACT 只守边界，HARNESS 官方收敛。
Workspace：Sandbox 负责运行、TOS 负责快照；本地环境直接使用宿主机文件系统。

运行阈值统一由 `agent-platform.runtime` 配置，包括工作区读写上限、状态回放限制、
上下文默认值、工具返回边界和渠道超时。配置不能突破代码中的路径、SQL 标识符、
供应商协议大小等安全边界。完整清单见
[运行参数配置化审计](../operations/configuration-hardcoding-audit-2026-12-09.md)。
MySQL 只保存状态和元数据，不再保存工作区文件正文。
```

## 2. 整体存储分层

| 层 | 存什么 | 真相源 |
| --- | --- | --- |
| 定义层 | Agent、Runtime、Prompt、工具绑定 | MySQL 控制面 |
| 文件配置层 | `AGENTS.md`、`tools.json`、`subagents/`、`knowledge/` | TOS 正文 + MySQL 指针/版本 |
| 运行工作区 | Sandbox `/workspace` 中的当前文件 | Sandbox PVC |
| 本地工作区 | Harness workspace 中的当前文件 | 宿主机文件系统 |
| 会话状态层 | LLM 消息、任务、计划、压缩摘要 | MySQL `md_agent_state` |
| 会话快照 | Sandbox 运行态文件 tar | TOS snapshot |
| 运行证据 | run、event、trace | MySQL 运行观测表 |

### 关键边界

- `MEMORY.md` 与 `memory/` 都是框架维护的运行时产物，不属于 TOS 可维护配置。
- 页面可以按用户和会话只读查看 `MEMORY.md`、`memory/**`，但不能保存或删除。
- state 仍然使用 MySQL，不使用 TOS 替代。
- TOS 承载 Sandbox 模式下的工作区配置正文和会话快照。
- 本地模式直接读写宿主机工作区，不创建 MySQL 工作区 KV。

## 3. 状态存储

### 3.1 REACT：只保证上下文有界

```text
估算 Token
  -> 未超预算：直接调用模型
  -> 超预算：
       裁剪较早的大工具结果
       -> 删除旧完整轮次
       -> 截断单条超长文本
       -> 模型仍 overflow：紧急裁剪并重试一次
       -> 仍失败：CONTEXT_OVERFLOW
```

REACT 不做长期记忆，不生成摘要，不写 `MEMORY.md`，也不启用 HARNESS 的记忆和结果驱逐体系。

它解决的问题是：**上下文不能无限增长，长会话必须有硬上界。**

### 3.2 HARNESS：继续使用官方上下文体系

HARNESS 使用框架提供的：

- 自动压缩；
- 工具结果驱逐；
- 长期记忆 Flush / Consolidation；
- session / workspace 上下文。

平台负责把数据库配置转换成框架参数，不重复实现一套压缩引擎。

### 3.3 配置生效链路

```text
md_agent_runtime / md_agent_memory
  -> AgentDefinitionResolver
  -> ContextPolicyResolver
  -> EffectiveContextPolicy
  -> ConfigurableAgentBuilder
```

核心原则：

> Resolver 决定最终配置是什么，Builder 只负责装配。

优先级可以记为：

```text
上下文预算：显式预算 > 模型窗口 80% > 80K
压缩/记忆模型：专属模型 > 辅助模型 > 主模型
Flush：旧版 flushTrigger > 简化模式 > DEFAULT 10 分钟节流
```

### 3.4 状态同步机制

REACT 裁剪后必须同时更新：

1. 本轮传给模型的 `ReasoningInput.messages()`；
2. 持久化 `AgentState.contextMutable()`。

如果只改本次输入，下一轮旧上下文会重新出现；如果只改 state，本轮模型仍然会收到超限上下文。

### 3.5 历史事实不重写

配置改变只影响后续新 run：

```text
run 1：DEFAULT / 80K
修改配置为 CUSTOM / 100
run 2：CUSTOM / 100
```

重新打开 run 1 时，仍显示当时实际使用的 `DEFAULT / 80K`。历史 run 记录的是执行时策略，不是当前配置。

## 4. 工作区存储

### 4.1 Sandbox 模式：TOS 版本化配置仓库

```text
页面 CRUD
  -> TOS 不可变 revision 对象
  -> MySQL 当前指针、版本、checksum、审计
  -> 下一次 Agent 调用
  -> 同步中间件按 revision 注入 Sandbox
```

TOS 保存：

- `AGENTS.md`
- `tools.json`
- `subagents/**`
- `knowledge/**`

MySQL 保存：

- 当前文件指针；
- TOS object key；
- ETag、SHA-256、文件大小；
- `entity_version`；
- revision；
- 操作人、变更说明和历史版本。

### 4.2 页面双模式

TOS 模式（Sandbox 开启）：

- `AGENTS.md`、`tools.json`、`subagents/`、`knowledge/` 新增、编辑和删除；
- Agent 基线与用户覆盖；
- 版本历史；
- 两个版本的 diff；
- 旧版本回滚；
- tombstone 软删除；
- 宿主机模板迁移到 TOS；
- Agent 级数据权限校验。

LOCAL 模式（Sandbox 关闭）：

- 页面直接读写宿主机 Harness workspace；
- 不要求配置 TOS 凭证；
- 可写文件立即落盘；
- `MEMORY.md`、`memory/` 等运行态目录继续只读；
- MySQL 工作区 KV 迁移入口已移除。

### 4.3 LOCAL 模式直接落盘

```text
页面 CRUD
  -> /api/workspace/file
  -> 本地文件系统直连
  -> <agent workspace>/<userId>
```

没有第二份 MySQL 文件副本，也没有 TOS 配置 revision。页面保存结果就是文件的实际内容。

### 4.4 并发控制

更新时必须携带 `expectedVersion`：

```text
当前版本 != expectedVersion
  -> 409 CONFLICT
```

这样两个页面同时编辑同一文件时，不会静默覆盖。

### 4.5 写入与历史

```text
更新请求
  -> 分配新 revision
  -> 生成新的不可变 TOS 对象
  -> 事务更新 MySQL 当前指针
  -> 写入版本和审计行
```

MySQL 当前指针是读取入口；TOS revision 对象是正文历史。

### 4.6 Sandbox 生效机制

每次 HARNESS Agent 调用前检查：

```text
读取 /workspace/.workspace-config-revision
  -> revision 未变化：跳过
  -> revision 变化：
       先应用 Agent 配置
       再应用 USER 覆盖
       上传新增/修改文件
       删除 tombstone 文件
       写入新的 revision marker
```

同步失败会中止本次 Agent 调用，避免继续使用过期配置。

### 4.7 配置与会话快照分离

TOS 会话快照会主动排除：

```text
AGENTS.md
tools.json
subagents/
knowledge/
.workspace-config-revision
```

原因是：

- 配置由 TOS 配置仓库单独管理；
- Sandbox 快照只保存运行态文件；
- 否则旧快照恢复时可能覆盖页面刚保存的新配置。

### 4.8 运行态文件只读浏览

Sandbox 模式下，页面不直接读运行中的容器，而是沿框架已经持久化的状态定位快照：

```text
(agent, userId, sessionId)
  -> MySQL 中的 SandboxState
  -> snapshot.id
  -> TOS 会话快照 tar
  -> 只读提取 MEMORY.md / memory/**
```

接口只提供 GET：

```text
GET /api/workspace/runtime/sessions
GET /api/workspace/runtime/files
GET /api/workspace/runtime/file
```

`MEMORY.md` 和 `memory/` 不进入 TOS 可维护配置 CRUD。若把 `MEMORY.md`
同时当作页面可写配置，页面保存与框架记忆写入会互相覆盖，形成无法解释的双写。

## 5. 两条链路放在一起

```text
                         ┌─ 定义层：MySQL 控制面
Agent 一次调用
  ├─ 状态层：MySQL state -> 恢复模型上下文
  ├─ 配置层：Sandbox 用 TOS revision；本地直接用宿主机文件
  ├─ 文件层：Sandbox PVC 或宿主机 workspace
  └─ 证据层：MySQL trace -> 记录这次实际发生了什么
```

## 6. 核心不变量

### 状态侧

1. REACT 只做有界上下文，不沉淀长期记忆。
2. HARNESS 不允许关闭上下文保护。
3. Resolver 是默认值和优先级的唯一出口。
4. 工具调用和工具结果必须成对保留。
5. 最新 USER 消息必须保留。
6. 历史 run 的策略不能被当前配置重写。
7. 裁剪后本次输入和持久化 state 必须同步更新。
8. 所有异常最终必须进入明确终态。

### 工作区侧

1. 页面只操作逻辑路径，不直接操作 TOS object key。
2. Sandbox + TOS 模式下，TOS 正文不可变，每次更新生成新 revision。
3. MySQL 只保存版本指针、审计和状态，不保存工作区文件正文。
4. Sandbox + TOS 模式的页面写入必须进行版本校验。
5. Sandbox + TOS 配置通过 revision 同步，本地模式直接落盘。
6. 配置与会话快照分离。
7. Sandbox + TOS 模式删除先 tombstone，版本对象不会立即物理删除。
8. 所有工作区操作必须校验 Agent 资源权限和逻辑路径。
9. `MEMORY.md` 与 `memory/` 仅允许运行态只读浏览，不进入配置写入、删除和回滚链路。
10. `fs_backend=REMOTE` 仅为历史兼容，装配时按本地文件系统处理。

## 7. 快速回忆版

```text
状态：
  DB 配置统一解析；
  REACT 守边界，HARNESS 官方收敛；
  本次输入与 state 同步；
  历史 run 的策略和指标不改写。

工作区：
  Sandbox PVC 存运行热文件，TOS 存快照；
  Sandbox 配置正文进 TOS，MySQL 只存指针/版本/审计；
  本地模式直接读写宿主机，不存在 MySQL 工作区副本；
  Agent 调用前按 revision 同步 Sandbox；
  会话快照排除受管配置。
```

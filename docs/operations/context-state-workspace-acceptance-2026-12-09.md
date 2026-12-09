# 状态存储与工作区最终实现验收

> 验收日期：2026-12-09  
> 验收范围：Agent 状态存储、REACT/HARNESS 上下文策略、本地文件系统工作区、Sandbox + TOS 工作区、运行态记忆只读浏览、MySQL 文件正文退出。  
> 能力说明：[上下文状态与工作区存储机制](../architecture/context-state-and-workspace.md)  
> 变更记录：[工作区移除 MySQL 文件存储](../changelog/agent/2026-12-08_workspace-local-filesystem.md)

## 1. 最终实现结论

最终实现遵循以下边界：

```text
状态正文       MySQL AgentState
状态配置       MySQL 控制面
运行工作区     Sandbox PVC 或宿主机文件系统
工作区配置     Sandbox 模式进 TOS；本地模式直接落盘
会话快照       TOS tar
工作区文件正文 不再写入 MySQL
```

需要特别确认：

1. MySQL 仍保存 AgentState、运行状态、配置指针、版本和审计元数据。
2. MySQL 不再保存工作区文件正文。
3. `fs_backend=REMOTE` 仅作为历史字段兼容，装配时按 LOCAL 处理。
4. `MEMORY.md`、`memory/**` 是框架运行态产物，页面只读。
5. Sandbox 模式的活动文件在 `/workspace`，释放后保存到 TOS。
6. 本地模式直接读写宿主机 `<agent workspace>/<userId>/`。

## 2. 环境准备

### 2.1 通用准备

- 已停止旧后端进程，避免旧 class 与新配置混用。
- 后端已完成编译。
- 前端开发服务可访问。
- 当前登录账号对目标 Agent 有读权限；写操作还需具备对应 Agent 的编辑权限。
- 准备至少一个 HARNESS Agent 和一个 REACT Agent。
- 验收期间不要手工修改数据库中的运行状态行。

### 2.2 本地模式准备

```yaml
agent-platform:
  sandbox:
    enabled: false
  workspace-root: D:/path/to/stable/workspace
```

建议 `workspace-root` 使用绝对路径。相对路径会随进程启动目录变化，可能产生多个 `workspace/` 目录。

本地模式不要求：

- Kubernetes Sandbox；
- Sandbox Router；
- TOS 凭证；
- MySQL Workspace KV。

### 2.3 Sandbox + TOS 模式准备

```yaml
agent-platform:
  sandbox:
    enabled: true
    namespace: md-agent-sandbox
    warm-pool-name: md-agent-pool
    router-url: http://sandbox-router-svc.md-agent-sandbox.svc.cluster.local:8080
    isolation-scope: SESSION
    snapshot:
      tos:
        region: cn-beijing
        endpoint: tos-cn-beijing.volces.com
        bucket: REPLACE_ME
        access-key: REPLACE_ME
        secret-key: REPLACE_ME
        prefix: md-agent-platform/sandbox-snapshots
```

前置检查：

```bash
kubectl -n md-agent-sandbox get sandboxwarmpools,pods,svc
kubectl get --raw /readyz
```

TOS 凭证必须有效，但不得写入验收记录或截图。

### 2.4 运行参数配置

工作区、状态、上下文、工具返回上限和渠道参数统一位于：

```yaml
agent-platform:
  runtime:
    workspace: {}
    state: {}
    trace: {}
    tools: {}
```

完整默认值见 `application.example.yml`。应用启动时会校验正数、超时和线程池关系，配置错误应直接阻止启动。

专项检查：

- 临时把 `runtime.async.core-pool-size` 设为 0，启动应失败并指出配置键。
- 临时把 `runtime.async.core-pool-size` 设为大于 `max-pool-size`，启动应失败。
- 恢复配置后可正常启动。

## 3. 状态存储验收

### ST-01：REACT 上下文策略读取

步骤：

1. 打开 Agent 详情页，进入「上下文与记忆」。
2. 查看 `contextPolicyMode`、`maxContextTokens`。
3. 打开一次 REACT 运行链路。
4. 展开任意模型调用节点。

预期：

- 页面显示中文策略名称，如“默认”“自定义”“关闭”。
- `OFF` 时不启用平台上下文保护。
- `DEFAULT` 且模型声明窗口时，预算为模型窗口的 80%。
- 模型未声明窗口时，平台回退预算为 80K Token。
- `CUSTOM` 时使用显式 `maxContextTokens`。
- 链路节点显示处理前 Token、处理后 Token 和上下文统计来源。

通过标准：

- [ ] 页面策略与数据库一致
- [ ] 链路指标与当次运行一致
- [ ] 历史 run 不因后续配置修改而变化

### ST-02：预算内不切割

步骤：

1. 将 REACT Agent 设置为 `DEFAULT` 或足够大的 `CUSTOM` 预算。
2. 发起一轮不会超过预算的对话。
3. 打开对应链路模型节点。

预期：

```text
contextTokensBefore = contextTokensAfter
contextToolResultsPruned 为空或 0
contextMessagesDropped 为空或 0
contextTruncated = false
contextOverflowRetried = false
```

通过标准：

- [ ] 没有发生工具结果清理
- [ ] 没有发生消息丢弃
- [ ] 没有发生文本截断
- [ ] 没有发生溢出重试

### ST-03：超预算触发上下文切割

步骤：

1. 将 REACT Agent 设置为较小的 `CUSTOM` 预算。
2. 构造超过预算的长上下文。
3. 发起对话。
4. 查看链路模型节点。

预期：

- `contextTokensAfter < contextTokensBefore`。
- 至少命中以下一项：
  - 清理较早的工具结果；
  - 删除旧完整轮次；
  - 截断超长文本。
- 模型仍返回上下文溢出时，只执行一次紧急裁剪和重试。
- 仍失败时 run 进入明确失败终态，错误码为 `CONTEXT_OVERFLOW`。
- 本轮发送内容与持久化 `AgentState.contextMutable()` 同步更新。

通过标准：

- [ ] 本次模型输入已裁剪
- [ ] 持久化状态与本次输入一致
- [ ] 没有无限重试
- [ ] 失败有明确错误码

### ST-04：HARNESS 状态持久化

步骤：

1. 使用 HARNESS Agent 完成一轮对话。
2. 关闭或重启后端。
3. 使用同一 `userId + sessionId` 继续对话。

预期：

- 会话上下文从 MySQL AgentState 恢复。
- 历史消息、工具状态、任务和计划不丢失。
- 页面「会话记录」「状态存储」仍能定位同一会话。

通过标准：

- [ ] 重启后可续聊
- [ ] 状态表存在该会话
- [ ] 恢复内容不是 TOS 工作区快照替代

### ST-05：状态存储边界

步骤：

1. 打开「状态存储」页面。
2. 查看数据库名、状态表和会话详情。
3. 对照 MySQL。

预期：

- 状态数据来自 `md_agent_state`。
- 链路页面展示当次实际策略。
- 修改当前 Agent 配置不会重写历史 run 记录的策略。

通过标准：

- [ ] 数据库名正确
- [ ] 状态表可读
- [ ] 会话槽位可读
- [ ] 历史策略不被当前配置覆盖

## 4. 本地工作区验收

### LW-01：模式识别

步骤：

1. 使用 `agent-platform.sandbox.enabled=false` 启动后端。
2. 打开「工作区」列表。
3. 进入一个 HARNESS Agent。

预期：

- 列表存储模式显示“本机文件系统”。
- 详情页显示“本机工作区”。
- 不显示 TOS 配置版本、TOS revision 和 Sandbox 运行态 Tab。
- 页面说明文件直接读写宿主机。

通过标准：

- [ ] 页面进入 LOCAL 模式
- [ ] 不要求 TOS 凭证
- [ ] 不显示 MySQL KV 迁移入口

### LW-02：用户工作区定位

步骤：

1. 打开一个已有运行记录的 HARNESS Agent。
2. 观察 `userId` 下拉框。
3. 检查宿主机路径。

预期：

```text
<agent workspace>/<userId>/
```

示例：

```text
D:/data/md-agent-platform/workspace/harness_custom_context_agent/admin/
```

页面应显示该用户目录下的真实文件，而不是固定基线目录。

通过标准：

- [ ] 默认自动选择最近使用的 `userId`
- [ ] 手工切换 `userId` 后目录随之切换
- [ ] 清空 `userId` 可查看基线目录
- [ ] 页面文件与磁盘目录一致

### LW-03：可维护文件新增、修改、删除

建议使用 `AGENTS.md` 或 `knowledge/acceptance.md`。

步骤：

1. 新建测试文件。
2. 写入唯一标记，例如 `acceptance-20261209-v1`。
3. 保存。
4. 在宿主机直接读取该文件。
5. 修改内容并再次保存。
6. 删除测试文件。

预期：

- 保存后磁盘立即出现文件。
- 修改后页面和磁盘内容一致。
- 删除后磁盘文件立即消失。
- MySQL 中没有对应工作区文件正文版本。

通过标准：

- [ ] 新建成功
- [ ] 修改成功
- [ ] 删除成功
- [ ] 页面与磁盘一致
- [ ] 无 MySQL 文件正文

### LW-04：运行态文件只读

步骤：

1. 找到 `MEMORY.md` 或 `memory/`。
2. 打开文件。

预期：

- 可以查看内容、大小和修改时间。
- 不显示保存按钮。
- 不显示删除按钮。
- 直接调用写接口应被路径守卫拒绝。

通过标准：

- [ ] `MEMORY.md` 只读
- [ ] `memory/**` 只读
- [ ] 无法覆盖框架记忆

### LW-05：路径与权限保护

分别尝试：

```text
../outside.md
/etc/passwd
C:\Windows\win.ini
.env
code/secret.txt
```

预期：

- 返回 400 `PATH_GUARD` 或业务拒绝。
- 不读取、不写入工作区外文件。
- 无 Agent 权限的账号无法访问目标工作区。

通过标准：

- [ ] 路径穿越被拒绝
- [ ] 隐藏路径被拒绝
- [ ] 代码目录不被工作区接口暴露
- [ ] Agent 级鉴权生效

### LW-06：REMOTE 历史值兼容

步骤：

1. 将测试 Agent 的 `fs_backend` 保持为历史值 `REMOTE`。
2. 在 Sandbox 关闭状态重启。
3. 打开工作区和日志。

预期：

- 不创建 Workspace KV 连接池。
- 不读取 MySQL 文件正文。
- 日志提示 `REMOTE` 已废弃并按 LOCAL 装配。
- 页面仍使用宿主机工作区。

可选数据归一：

```sql
UPDATE `md_agent_workspace`
SET `fs_backend` = 'LOCAL'
WHERE UPPER(COALESCE(`fs_backend`, '')) = 'REMOTE';
```

该脚本不会删除数据库或文件。

通过标准：

- [ ] `REMOTE` 不导致启动失败
- [ ] 不再使用 MySQL Workspace KV
- [ ] 工作区继续可用

## 5. Sandbox + TOS 工作区验收

### SW-01：模式识别

步骤：

1. 使用 `agent-platform.sandbox.enabled=true` 启动。
2. 打开 HARNESS Agent 工作区。

预期：

- 工作区列表显示“Sandbox + TOS”。
- 详情页提供：
  - 可维护配置；
  - 运行态文件（只读）。
- 页面不直接编辑运行中的 Sandbox 文件系统。

通过标准：

- [ ] 页面进入 TOS 模式
- [ ] TOS 配置页与运行态页分离
- [ ] 配置正文不来自 MySQL

### SW-02：TOS 配置 CRUD 与版本

步骤：

1. 新建 `knowledge/acceptance.md`。
2. 修改一次内容。
3. 查看版本历史。
4. 对比两个版本。
5. 回滚到指定版本。
6. 删除文件。

预期：

- 每次写入生成新 revision 和不可变 TOS 对象。
- MySQL 只保存当前指针、版本、checksum 和审计。
- diff 展示新增/删除行。
- 回滚生成新 revision，不修改旧对象。
- 删除为 tombstone，历史版本仍可恢复。

通过标准：

- [ ] 新建成功
- [ ] 修改成功
- [ ] 版本历史完整
- [ ] diff 正确
- [ ] 回滚成功
- [ ] tombstone 可恢复

### SW-03：版本冲突

步骤：

1. 两个页面同时打开同一文件。
2. 页面 A 先保存。
3. 页面 B 使用旧 `expectedVersion` 保存。

预期：

- 页面 B 返回 409。
- B 无法静默覆盖 A 的修改。
- 页面提示刷新后重试。

通过标准：

- [ ] 返回 409
- [ ] 无静默覆盖
- [ ] 错误提示明确

### SW-04：下一次 Agent 调用同步

步骤：

1. 页面保存 `AGENTS.md` 或 `knowledge/acceptance.md`。
2. 不重启 Sandbox，直接发起下一次 HARNESS 对话。
3. 让 Agent 读取该文件。

预期：

- 调用前检测 `.workspace-config-revision`。
- revision 变化时先应用 Agent 基线，再应用用户覆盖。
- 新增/修改文件上传到 Sandbox。
- tombstone 文件从 Sandbox 删除。
- 同步失败时本次调用中止，不继续使用旧配置。

通过标准：

- [ ] revision 变化触发同步
- [ ] Agent 能读取新文件
- [ ] 删除文件不再可见
- [ ] 同步失败不会静默降级

### SW-05：会话快照排除配置

步骤：

1. 完成一次 Sandbox 会话。
2. 下载或检查 TOS 会话 tar。

预期 tar 中不包含：

```text
AGENTS.md
tools.json
subagents/
knowledge/
.workspace-config-revision
```

运行态文件和用户修改仍可恢复。

通过标准：

- [ ] 配置未进入会话快照
- [ ] 快照可恢复运行态
- [ ] 旧快照不会覆盖新配置

### SW-06：运行态文件只读浏览

步骤：

1. 完成一次会话并等待 Sandbox 释放。
2. 在工作区选择 `userId + sessionId`。
3. 打开运行态文件。

预期：

- 页面路径：

```text
MySQL SandboxState -> snapshot.id -> TOS tar
```

- 可查看 `MEMORY.md`、`memory/**`。
- 页面提供 snapshot id、来源、大小、修改时间。
- 接口只有 GET。
- 不提供保存、删除、版本和回滚。

通过标准：

- [ ] 能定位最近快照
- [ ] 能查看记忆内容
- [ ] 内容只读
- [ ] 无运行态写接口

### SW-07：Snapshot 缺失处理

步骤：

1. 选择一个尚未完成过 Agent 调用的会话。
2. 或清理测试快照对象。

预期：

- 页面提示尚无运行态快照或快照对象不存在。
- 不创建新 Sandbox 来“读一下”。
- 不返回伪造空文件。

通过标准：

- [ ] 缺失状态清晰
- [ ] 不创建额外 Sandbox
- [ ] 不产生误导性内容

## 6. 数据边界验收

### DB-01：MySQL 不再保存工作区正文

检查：

```sql
SHOW DATABASES LIKE 'md_agent_workspace';
SHOW CREATE TABLE `md_agent_workspace`;
SELECT agent_name, fs_backend FROM `md_agent_workspace`;
```

预期：

- 旧库可能存在，但新启动不再创建 Workspace KV 数据源。
- `md_agent_workspace` 业务表只保存工作区元数据。
- 不存在新的工作区文件正文表或 KV 行。
- 不再有 `workspaceKvDataSource` / `workspaceKvStore` Bean。

通过标准：

- [ ] 启动日志无 Workspace KV 初始化
- [ ] MySQL 只保存状态/元数据/指针
- [ ] 文件正文在磁盘、Sandbox 或 TOS

### DB-02：配置元数据仍可追踪

```sql
SELECT * FROM `md_workspace_config_catalog`;
SELECT * FROM `md_workspace_config_file`;
SELECT * FROM `md_workspace_config_version`;
```

预期：

- 只记录 revision、object key、checksum、版本和审计。
- 文件正文从 TOS 读取。

通过标准：

- [ ] 当前指针可追踪
- [ ] 版本可追踪
- [ ] 审计可追踪
- [ ] MySQL 不承担正文

## 7. 自动化回归

### 7.1 后端

```bash
cd agent-platform
mvn -pl md-agent-bootstrap -am -DskipTests compile
mvn -pl md-agent-server -am \
  -Dtest=WorkspaceConfigServiceTest,WorkspaceRuntimeServiceTest,WorkspacePathGuardTest,TosRemoteSnapshotClientTest \
  -Dsurefire.failIfNoSpecifiedTests=false test
```

预期：

- 编译通过。
- 工作区相关测试全部通过。

### 7.2 前端

```bash
cd md-platform-frontends/agent-contro-plane
npm run typecheck
npm test
npm run build
```

预期：

- TypeScript 检查通过。
- 全量测试通过。
- 生产构建通过。

### 7.3 完整验证记录

| 项目 | 结果 | 证据 |
| --- | --- | --- |
| 后端编译 |  |  |
| 后端工作区测试 |  |  |
| 前端类型检查 |  |  |
| 前端全量测试 |  |  |
| 前端生产构建 |  |  |

## 8. 验收结果汇总

| 编号 | 项目 | 结果 | 验收人 | 备注 |
| --- | --- | --- | --- | --- |
| ST-01 | REACT 上下文策略 |  |  |  |
| ST-02 | 预算内不切割 |  |  |  |
| ST-03 | 超预算切割 |  |  |  |
| ST-04 | HARNESS 状态持久化 |  |  |  |
| ST-05 | 状态存储边界 |  |  |  |
| LW-01 | 本地模式识别 |  |  |  |
| LW-02 | 用户工作区定位 |  |  |  |
| LW-03 | 本地文件 CRUD |  |  |  |
| LW-04 | 运行态只读 |  |  |  |
| LW-05 | 路径与权限 |  |  |  |
| LW-06 | REMOTE 兼容 |  |  |  |
| SW-01 | Sandbox 模式识别 |  |  |  |
| SW-02 | TOS CRUD 与版本 |  |  |  |
| SW-03 | 版本冲突 |  |  |  |
| SW-04 | 下一次调用同步 |  |  |  |
| SW-05 | 快照排除配置 |  |  |  |
| SW-06 | 运行态只读浏览 |  |  |  |
| SW-07 | Snapshot 缺失 |  |  |  |
| DB-01 | 文件正文退出 MySQL |  |  |  |
| DB-02 | 配置元数据追踪 |  |  |  |

## 9. 最终验收结论

- [ ] 通过
- [ ] 有条件通过
- [ ] 不通过

验收人：

验收日期：

遗留问题：

```text

```

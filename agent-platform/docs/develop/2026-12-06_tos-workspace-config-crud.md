# TOS 工作区配置仓库与页面 CRUD

日期：2026-12-06

## 结论

可维护工作区文件不再直接写入某个运行中的 Sandbox，也不以 MySQL KV 为主存储：

```text
页面 CRUD
  -> TOS 不可变 revision 对象
  -> MySQL 当前指针 / ETag / checksum / 版本审计
  -> Agent 调用前按 revision 投影到 Sandbox /workspace
```

运行态文件仍由 Sandbox PVC 承载，并在 Sandbox 释放时上传为会话快照。配置文件和会话快照分离：
`AGENTS.md`、`tools.json`、`subagents/`、`knowledge/` 不进入会话 tar。

## 数据分层

| 层 | 位置 | 生命周期 |
| --- | --- | --- |
| 可维护配置 | TOS `workspace-config` + MySQL 指针 | Agent 级长期存在，可版本化和恢复 |
| 用户覆盖配置 | TOS `scope=user` + MySQL 指针 | 用户在 Agent 配置上的覆盖层 |
| 运行态工作区 | Sandbox RWO PVC | 会话运行期间 |
| 会话恢复快照 | TOS `sandbox-snapshots` | 与 `(agent, isolationScope, isolationValue)` 关联 |
| 会话上下文 | MySQL `md_agent_state` | 与会话关联，不进入对象存储热路径 |

## TOS 对象

```text
md-agent-platform/workspace-config/v1/agents/{agent}/
  scopes/agent/{agent}/revisions/{revision}/{base64Path}
  scopes/user/{userId}/revisions/{revision}/{base64Path}
```

对象正文不可变。更新创建新对象，MySQL 当前指针的事务提交失败时，旧指针保持不变，新对象成为
可清理孤儿，不会被误认为当前版本。

## MySQL 元数据

- `md_workspace_config_catalog`：`(agent, scopeType, scopeId)` 的单调 revision。
- `md_workspace_config_file`：当前文件指针、ETag、SHA-256、大小、实体版本和 tombstone。
- `md_workspace_config_version`：每次创建、更新、删除的不可变版本及操作人、变更说明。

正文、二进制大对象和 Markdown 内容不进入 MySQL。

## 页面 API

```text
GET    /api/workspace/config/agents
GET    /api/workspace/config/files?agentName=&scopeType=AGENT&path=
GET    /api/workspace/config/file?agentName=&scopeType=AGENT&path=AGENTS.md
PUT    /api/workspace/config/file
DELETE /api/workspace/config/file?agentName=&scopeType=AGENT&path=
GET    /api/workspace/config/versions?agentName=&path=
GET    /api/workspace/config/diff?...&fromVersionId=&toVersionId=
POST   /api/workspace/config/rollback
POST   /api/workspace/config/migrate
```

`PUT` 请求示例：

```json
{
  "agentName": "workwx_agent",
  "scopeType": "AGENT",
  "path": "AGENTS.md",
  "content": "# Agent instructions\n",
  "expectedVersion": 3,
  "changeNote": "调整工具使用规则"
}
```

首次创建时 `expectedVersion` 为空；已有文件必须携带当前 `entityVersion`，否则返回 `409 CONFLICT`。
删除采用 tombstone，版本对象不会立即物理删除。

## Sandbox 生效语义

每次 HARNESS Agent 调用在 `onAgent` 阶段检查：

```text
active sandbox
  -> read /workspace/.workspace-config-revision
  -> 若 revision 未变化则跳过
  -> 先应用 Agent 配置，再应用 USER 覆盖
  -> 上传变更文件 / 删除 tombstone
  -> 写入新 revision marker
```

因此页面保存返回 `effectiveAt=NEXT_AGENT_CALL`。不需要为了配置更新销毁所有活跃 Sandbox。
配置同步失败会中止本次 Agent 调用，避免继续使用过期策略。

## 迁移

`POST /api/workspace/config/migrate` 支持 `dryRun`：

- `LOCAL`：从宿主机 Harness 模板导入 Agent 级配置。
- `MYSQL_KV`：读取旧 `agentscope_store` 中 `root` / `subagents` / `knowledge` 命名空间，
  按原 userId 导入 USER 覆盖层。

建议先 dry-run 核对文件数和路径，再执行正式迁移；旧 MySQL KV 和本地模板保留一个回滚周期。

## 部署

执行增量 DDL：

```bash
mysql ... < workspace-config-schema-2026-12-06.sql
```

沿用现有 TOS AK/SK，配置独立前缀：

```yaml
agent-platform:
  sandbox:
    snapshot:
      tos:
        workspace-config-prefix: md-agent-platform/workspace-config
```

Git 忽略规则只允许忽略明确的运行时目录，不能再使用 `**/workspace/`，否则会忽略 Java
`controller/workspace`、`server/workspace` 和 `model/workspace` 源码包。

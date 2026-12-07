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

## 代码评审与修复

部署前复查了管理端权限、TOS/MySQL 一致性、路径保护、乐观锁和 Sandbox 同步失败语义。

已修复两个阻断问题：

1. `/api/workspace` 直接操作运行态工作区的接口只受平台级权限保护，没有校验调用方能否访问具体
   Agent。现在所有按 Agent 读取、写入、删除的入口都经过 `resourceAccessAuthorizer`，Agent 列表也按
   创建人/数据角色过滤。
2. Sandbox 配置同步原先只捕获命令异常，没有检查 `ExecResult.exitCode`。`rm`、`mkdir` 或 revision
   marker 写入返回非零时可能继续执行 Agent，违反“同步失败中止本次调用”的约定。现在这些命令失败会
   抛出 `UNAVAILABLE`，并补充了失败路径测试。

Review 后保留的非阻断限制：

- `/api/workspace` 是运行态文件管理入口，直接修改的是当前 Sandbox/工作区副本，不产生版本历史；
  需要版本、回滚和下一次调用生效的配置应使用 `/api/workspace/config`。
- diff 目前使用 LCS 矩阵，最大 4,000 行；并发大文件 diff 会产生较高瞬时内存，后续可换增量 diff 库。
- `TosWorkspaceObjectStore#get` 将 TOS 读取异常统一映射为 `NOT_FOUND`，网络/权限错误的具体语义后续可细化。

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

## 2026-12-06 部署记录

目标环境：

```text
主机：ubuntu@106.53.145.158
命名空间：md-admin-platform
入口：http://106.53.145.158:30981/
镜像：md-agent-platform:v20261206-workspace1
前端镜像：md-frontend:v20261206-workspace1
备份：/apps/md-admin-platform/backups/workspace-20261206-182228
```

发布前确认以下表已存在：

```text
md_workspace_config_catalog
md_workspace_config_file
md_workspace_config_version
```

部署过程中发现 Agent Deployment 缺少 `SPRING_PROFILES_ACTIVE=prod`，新 Pod 会以 `local`
启动，导致 Nacos 配置未加载、健康探针因鉴权返回 401。已在 K8s 清单和线上 Deployment 中补上
该环境变量；最终启动日志确认：

```text
profile=prod
Nacos dataId=md-agent-platform 加载成功
workspace-config TOS endpoint=tos-cn-beijing.volces.com bucket=jinran
security issuer=http://106.53.145.158:30981
permit-all=4
```

`md-agent-platform` 和 `md-agent-platform.yaml` 两套 Nacos dataId 均已更新并包含：

```yaml
agent-platform:
  sandbox:
    snapshot:
      tos:
        workspace-config-prefix: md-agent-platform/workspace-config
```

发布后验收：

- Agent Deployment 1/1 Ready；
- `/agent-platform/actuator/health/liveness`、`readiness` 均返回 200；
- 响应均只有一个 `X-Request-ID`；
- 工作区接口无 JWT 时返回 401，资源级权限已生效；
- 工作区前端已切换到 `/api/workspace/config/**`，线上 bundle 不再引用运行态
  `/api/workspace/files`；
- `/agent-platform/actuator/prometheus` 通过公共入口仍返回 404，Prometheus 继续走集群内抓取。

首次 `MYSQL_KV` 迁移曾因运行 Secret 中仍是 MinIO 占位 endpoint、占位 AK/SK 和错误 bucket
失败。修正为实际 TOS endpoint、凭证和 `jinran` bucket 后，`monitoring_agent` 的
USER scope `console` 成功导入 `MEMORY.md`（17,499 bytes），revision 为 `r4`、实体版本为 `v2`，
随后通过配置读取接口返回 200。

回滚点：使用备份目录中的旧 JAR 和 Deployment YAML 恢复；Nacos 旧内容也保存在同目录的
`nacos-md-agent-platform*.json`。前端回滚点为
`/apps/md-admin-platform/backups/frontend-workspace-20261206-183700` 和旧镜像
`md-frontend:v20261206-obs1`。

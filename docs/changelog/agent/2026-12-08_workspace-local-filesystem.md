# 工作区移除 MySQL 文件存储

日期：2026-12-08

## 变更

- HARNESS 工作区不再使用 `fs_backend=REMOTE` 的 MySQL KV。
- Sandbox 开启时，工作区正文位于 `/workspace`，释放后保存为 TOS 会话快照。
- Sandbox 关闭时，工作区直接使用宿主机文件系统。
- 工作区页面按运行模式切换：
  - Sandbox：TOS 可维护配置 + 运行态只读文件；
  - 本地：直接对本机工作区文件做增删改查。
- MySQL 只保留 AgentState、运行状态、工作区配置指针、版本和审计元数据。
- `fs_backend=REMOTE` 作为历史字段兼容，装配时按 LOCAL 处理。
- 删除旧 MySQL workspace KV 数据源、Store Bean、配置项和迁移入口。

存量环境可执行
`agent-platform/md-agent-bootstrap/src/main/resources/db/workspace-remove-mysql-kv-2026-12-08.sql`
把 `fs_backend` 从 `REMOTE` 归一为 `LOCAL`；脚本不删除数据库或文件。

## 存储边界

```text
Sandbox 模式：
  Sandbox PVC -> 活动工作区
  TOS         -> 配置正文 / 会话快照

本地模式：
  宿主机 workspace -> 活动工作区

MySQL：
  state / metadata / pointer / audit
```

## 验证

- `WorkspaceConfigServiceTest`
- `WorkspaceRuntimeServiceTest`
- `WorkspacePathGuardTest`
- `TosRemoteSnapshotClientTest`
- 前端 TypeScript 检查
- 工作区 TOS / LOCAL 双模式渲染测试

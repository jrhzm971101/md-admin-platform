# SESSION 沙箱改为销毁前冷快照

## 背景

SESSION 复用已经保留存活 SandboxClaim，但框架默认在每次 `release` 时调用
`sandbox.stop()` 全量上传 `/workspace` 到 TOS。实测 3 个代码仓库约 60 MB，单次上传
约 157 秒，并且上传发生在最终回答之后，导致页面答案已输出但 `done` 长时间不到。

## 现行策略

- 活跃 SandboxClaim 存续期间不每轮上传 TOS。
- 同一 session 下一轮直接 resume 存活 claim。
- 空闲或生命周期到期、平台准备删除 claim 前上传一次 TOS 冷快照。
- 快照失败时不删除 claim，下一轮清理任务重试，避免丢失未持久化代码。
- 下次该 session 启动时若 claim 不存在，框架从 TOS 恢复。

`SessionReusableKubernetesSandboxClient` 在 claim 注解记录 session 与 snapshot id；
`SandboxIdleCleanupJob` 删除 claim 前通过 Kubernetes exec 流式读取工作区 tar 并上传
原 snapshot id。

清理任务使用的 ServiceAccount 在 `md-agent-sandbox` namespace 需要
`pods/exec` 的 `create` 与 `get` 权限：前者用于建立 exec 子资源请求，后者用于
Fabric8 WebSocket 升级。缺少权限时清理任务会拒绝删除 claim，不会跳过冷快照。

## 页面读取

运行态文件按以下顺序选择来源：

1. claim 存活：实时沙箱 `LIVE_SANDBOX`。
2. claim 已销毁：上次 TOS 冷快照 `TOS_SNAPSHOT`。
3. `MEMORY.md` / `memory/**`：工作区 PVC，独立于上述两种来源。

根目录同时含实时代码与 PVC 记忆时显示 `LIVE_MIXED`；只有历史 TOS 快照与 PVC
记忆时显示 `MIXED`。

## 排除规则

`target/`、`node_modules/`、`dist/`、`build/` 等目录规则改为按路径段匹配任意层级，
覆盖 `code/<repo>/<module>/target/`，避免 Maven 构建产物进入冷快照。

## 单 Pod 约束

当前 `md-agent-workspace` 是 `ReadWriteOnce + local-path`，仅用于单节点单 Pod。
多副本部署前必须迁移为可靠的 RWX 共享存储，并补充跨 Pod 写锁/原子写与备份策略。

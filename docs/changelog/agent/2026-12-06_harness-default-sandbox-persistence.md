# HARNESS 默认沙箱与持久化接入

日期：2026-12-06

## 目标

`agent-platform` 中所有 HARNESS Agent 默认使用 Kubernetes Sandbox：

```text
HarnessAgent
  -> KubernetesFilesystemSpec
  -> SandboxClaim
  -> agent-sandbox-controller
  -> sandbox-router
  -> Sandbox Pod /workspace
```

同时启用 MySQL AgentStateStore、TOS 工作区快照和 MySQL 跨 Pod 执行租约锁。

## 代码接入点

- `ConfigurableAgentBuilder#applySandboxFilesystem`：统一给 HARNESS 注入 Sandbox。
- `SandboxInfrastructureConfig`：创建 Kubernetes、TOS、Snapshot、Lock Bean。
- `TosRemoteSnapshotClient`：上传/下载 tar 快照。
- `MysqlSandboxExecutionGuard`：MySQL 租约锁和自动续期。

`agent-platform.sandbox.enabled=false` 时才回退原来的 `fs_backend` 逻辑。

## 配置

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
        bucket: ${TOS_BUCKET}
        access-key: ${TOS_ACCESS_KEY}
        secret-key: ${TOS_SECRET_KEY}
        prefix: md-agent-platform/sandbox-snapshots
    mysql-lock:
      table-name: agent_sandbox_execution_lock
      lease-duration: 3m
      retry-interval: 200ms
```

## MySQL StateStore

启用沙箱后，HARNESS Agent 即使没有显式配置 `state_store`，也会创建
`MysqlAgentStateStore`：

```text
database: agent-platform.state-store-database
table:    state_table，为空时使用 agent name
```

## TOS 快照

```text
/workspace
  -> tar
  -> 移除根目录 "." 条目
  -> 排除 TOS 配置仓库管理的 AGENTS.md / tools.json / subagents / knowledge
  -> TOS PutObject
```

移除 tar 根条目是因为新 warmpool PVC 的 `/workspace` 可能由 root 持有；保留
`.` 的 mode/utime 会使非 root 解压失败。

可维护配置由
[`2026-12-06_tos-workspace-config-crud.md`](2026-12-06_tos-workspace-config-crud.md)
单独管理，并在每次 Agent 调用前按 revision 注入 Sandbox，避免旧会话快照覆盖页面刚保存的新配置。

## MySQL 执行锁

锁键：

```text
<agentName>:<isolationScope>:<isolationValue>
```

锁覆盖：

```text
acquire -> sandbox.start -> Agent/工具执行 -> sandbox.stop -> lease.close
```

租约默认 3 分钟，按三分之一周期自动续期。

## 部署

```bash
cd agent-platform/sandbox-runtime
docker build -t md-agent-sandbox-runtime:v2-java21 .
docker save md-agent-sandbox-runtime:v2-java21 | sudo k3s ctr images import -

kubectl apply -f sandbox-template.yaml
kubectl apply -f sandbox-warmpool.yaml

cd ../md-agent-bootstrap/src/main/resources/k8s
kubectl apply -f agent-sandbox-router.yaml
kubectl apply -f agent-sandbox-rbac.yaml
kubectl apply -f agent-sandbox-secret.yaml
kubectl apply -f md-agent-platform-cm.yaml
kubectl apply -f md-agent-platform.yaml
```

## 验证

```bash
mvn -pl agent-platform/md-agent-server -am \
  -Dtest=TosRemoteSnapshotClientTest,MysqlSandboxExecutionGuardTest \
  -Dsurefire.failIfNoSpecifiedTests=false test
```

真实 TOS：

```bash
TOS_BUCKET='<bucket>' \
TOS_ACCESS_KEY='<ak>' \
TOS_SECRET_KEY='<sk>' \
mvn -pl agent-platform/md-agent-server -am \
  -Dtest=TosRemoteSnapshotClientLiveTest \
  -Dsurefire.failIfNoSpecifiedTests=false test
```

已实测：TOS 上传 200、exists 200、下载 200、删除 204。

## 注意

`sandbox-runtime/server.py` 需要支持 Runtime `/execute`、文件 API、超时和
非 root 运行。业务自定义 `@Tool` 不自动进入沙箱，只有 Harness 内置 Shell/文件
工具由 SandboxFilesystem 承载。

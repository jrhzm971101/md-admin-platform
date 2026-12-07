# Agent Sandbox Runtime 标准部署 SOP（Java 21）

> 适用范围：基于 Kubernetes + `agent-sandbox-controller`，为 AgentScope Java Harness 准备隔离执行环境。
>
> 目标：在任意 Kubernetes 环境中，按本 SOP 重复完成镜像构建、导入、沙箱模板部署、冒烟测试、AgentScope 接入和回滚。
>
> 文中命令默认在 Linux shell 中执行；Windows 本机只用于源码编辑和 SSH/SCP。

## 1. 已验证基线

| 组件 | 已验证版本 |
| --- | --- |
| 操作系统 | Ubuntu 24.04 LTS amd64 |
| Kubernetes | K3s `v1.32.1+k3s1` |
| 容器运行时 | K3s containerd `1.7.23-k3s2` |
| agent-sandbox | `v1.0.11` |
| AgentScope Java | `2.1.0-BETA1` |
| Runtime 基础镜像 | `ubuntu:24.04` |
| JDK | OpenJDK `21.0.13.1` |
| Maven | `3.8.7` |
| Python | `3.12.3` |
| Node.js | `18.19.1` |
| Sandbox Runtime | `md-agent-sandbox-runtime:v2-java21` |

当前镜像按 `linux/amd64` 验证。其他 CPU 架构必须使用对应 buildx 平台，并确认 `JAVA_HOME` 路径正确。

当前 SOP 使用每个 SandboxClaim 独立的 `volumeClaimTemplates`。AgentScope Java `2.1.0-BETA1` 的 K8s 扩展尚未暴露较新版本的 `claimEnv`，不要在本版本中依赖共享 PVC + `subPathExpr` 方案。

## 2. 不做的事情

- 不把 shell 继续放在 Agent 业务 Pod 中执行。
- 不把 Docker Socket、业务 Secret、Kubernetes ServiceAccount Token 挂进沙箱。
- 不使用 AgentScope Runtime 的 `/tools/run_shell_command` 镜像替代 Harness 的 8888 Runtime 协议。
- 不允许代码类 Agent 在沙箱不可用时回落到 `LOCAL`。

## 3. 目录与命名约定

本 SOP 使用以下默认值：

```bash
SANDBOX_NAMESPACE=md-agent-sandbox
SANDBOX_TEMPLATE=md-agent-runtime
SANDBOX_POOL=md-agent-pool
SANDBOX_IMAGE=md-agent-sandbox-runtime:v2-java21
```

源码目录：

```text
agent-platform/sandbox-runtime/
├── Dockerfile
├── server.py
├── sandbox-template.yaml
├── sandbox-warmpool.yaml
└── sandbox-smoke-claim.yaml
```

## 4. 前置检查

### 4.1 检查 Kubernetes 和 Controller

```bash
kubectl get nodes -o wide
kubectl -n agent-sandbox-system get deploy,pod,svc
kubectl api-resources | grep agents.x-k8s.io
```

必须存在：

```text
sandboxes.agents.x-k8s.io
sandboxclaims.extensions.agents.x-k8s.io
sandboxtemplates.extensions.agents.x-k8s.io
sandboxwarmpools.extensions.agents.x-k8s.io
```

### 4.2 检查存储

```bash
kubectl get storageclass
```

必须至少有一个默认 StorageClass，或修改 `sandbox-template.yaml` 显式指定 `storageClassName`。

当前模板使用：

```yaml
accessModes: ["ReadWriteOnce"]
storage: 5Gi
```

### 4.3 检查资源

```bash
kubectl top nodes
df -h
free -h
```

建议每个预热沙箱至少预留：

| 资源 | Request | Limit |
| --- | ---: | ---: |
| CPU | 250m | 2 |
| Memory | 256Mi | 2Gi |
| Ephemeral Storage | 512Mi | 5Gi |
| PVC | 5Gi | 5Gi |

磁盘低于 5 GB 时不要构建镜像，先清理 Docker build cache、旧镜像和 journal。

## 5. 选择镜像分发方式

### 方式 A：私有镜像仓库（标准 Kubernetes 推荐）

适合普通 K8s、多节点集群和远程节点：

1. 构建多架构或目标架构镜像。
2. 推送到 Harbor、ACR、GHCR 或其他私有仓库。
3. `SandboxTemplate.image` 使用完整仓库地址。
4. `imagePullPolicy` 使用 `IfNotPresent`。

```yaml
image: registry.example.com/agent/md-agent-sandbox-runtime:v2-java21
imagePullPolicy: IfNotPresent
```

### 方式 B：本地导入 containerd（单节点 K3s 推荐）

适合单节点实验、离线环境和快速验证：

1. 构建镜像。
2. 流式导入 K3s containerd。
3. `imagePullPolicy` 使用 `Never`。

本地镜像没有推送到 Registry 时，必须使用 `Never` 或确保所有节点已完成导入。

## 6. 构建 Runtime 镜像

### 6.1 中国区网络

当前 [Dockerfile](../../../agent-platform/sandbox-runtime/Dockerfile) 默认使用腾讯云软件源：

```text
mirrors.cloud.tencent.com/ubuntu
mirrors.cloud.tencent.com/pypi/simple
```

海外或企业内网环境可以删除对应 `sed` 和 `--index-url`，使用环境自己的 Debian/Ubuntu/PyPI 镜像。

### 6.2 构建到私有仓库

```bash
cd agent-platform/sandbox-runtime

docker buildx build \
  --platform linux/amd64 \
  -t registry.example.com/agent/md-agent-sandbox-runtime:v2-java21 \
  --push .
```

生产环境应将 tag 固定为版本号或镜像 digest，不要使用 `latest`。

### 6.3 K3s 本地流式导入

```bash
set -o pipefail

docker save md-agent-sandbox-runtime:v2-java21 \
  | sudo k3s ctr images import -

sudo k3s ctr images ls | grep md-agent-sandbox-runtime
```

不要先生成数 GB 的 tar 文件再导入，除非需要离线传输。流式导入可显著减少峰值磁盘占用。

### 6.4 Kind / Minikube

Kind：

```bash
kind load docker-image md-agent-sandbox-runtime:v2-java21
```

Minikube：

```bash
minikube image load md-agent-sandbox-runtime:v2-java21
```

## 7. 单容器运行验证

在部署到 K8s 前先验证镜像本身：

```bash
docker run -d \
  --name md-sandbox-runtime-test \
  --read-only \
  --cap-drop=ALL \
  --security-opt no-new-privileges \
  --tmpfs /tmp:rw,mode=1777 \
  --tmpfs /workspace:rw,mode=1777 \
  -p 127.0.0.1:18888:8888 \
  md-agent-sandbox-runtime:v2-java21
```

```bash
curl -fsS http://127.0.0.1:18888/healthz
curl -fsS http://127.0.0.1:18888/capabilities

curl -fsS -X POST http://127.0.0.1:18888/execute \
  -H 'Content-Type: application/json' \
  -d '{"command":"java -version 2>&1 && javac -version && mvn -version | head -3","timeout_seconds":30}'
```

预期：

```text
openjdk version "21.x"
javac 21.x
Java version: 21.x
```

Java 21 编译验证：

```bash
curl -fsS -X POST http://127.0.0.1:18888/execute \
  -H 'Content-Type: application/json' \
  -d '{"command":"printf '\''public class Hello { public static void main(String[] a) { System.out.println(\"ok\"); } }'\'' > Hello.java && javac --release 21 Hello.java && java Hello","timeout_seconds":30}'
```

清理：

```bash
docker rm -f md-sandbox-runtime-test
```

## 8. 部署 SandboxTemplate

修改 [sandbox-template.yaml](../../../agent-platform/sandbox-runtime/sandbox-template.yaml)：

- 私有仓库：替换 `image` 和 `imagePullPolicy`。
- 本地 containerd：保留 `imagePullPolicy: Never`。
- 非默认 StorageClass：增加 `storageClassName`。
- ARM64：重新确认 `JAVA_HOME=/usr/lib/jvm/java-21-openjdk-arm64`。

应用：

```bash
kubectl apply -f sandbox-template.yaml
```

检查：

```bash
kubectl -n md-agent-sandbox get sandboxtemplates
```

## 9. 部署 WarmPool

```bash
kubectl apply -f sandbox-warmpool.yaml
```

检查状态：

```bash
kubectl -n md-agent-sandbox get \
  sandboxwarmpools,sandboxes,pods,pvc
```

正常情况下：

```text
WarmPool READY=1 DESIRED=1
Sandbox READY=True
Pod READY=1/1 STATUS=Running
PVC STATUS=Bound
```

如果 Pod 已经 Running，但 Sandbox 仍是 `DependenciesNotReady`，先等待 readinessProbe，不要立即删除 Pod。

## 10. 冒烟测试 SandboxClaim

```bash
kubectl apply -f sandbox-smoke-claim.yaml
kubectl -n md-agent-sandbox wait \
  --for=condition=Ready \
  sandboxclaim/md-sandbox-smoke \
  --timeout=120s
```

查看 Claim 领取的 Sandbox：

```bash
kubectl -n md-agent-sandbox get sandboxclaims,sandboxes,pods
```

领取 Claim 后，WarmPool 会自动补一个新的预热实例，因此短时间内看到 2 个 Pod 是预期行为：

```text
1 个已 Claim + 1 个继续预热
```

端口转发：

```bash
SANDBOX_NAME=$(kubectl -n md-agent-sandbox get sandboxclaim md-sandbox-smoke \
  -o jsonpath='{.status.sandbox.name}')

kubectl -n md-agent-sandbox port-forward "pod/${SANDBOX_NAME}" 18889:8888
```

验证：

```bash
curl -fsS http://127.0.0.1:18889/healthz

curl -fsS -X POST http://127.0.0.1:18889/execute \
  -H 'Content-Type: application/json' \
  -d '{"command":"pwd && id && java -version 2>&1","timeout_seconds":30}'
```

文件 API：

```bash
printf 'hello sandbox\n' > /tmp/hello.txt

curl -fsS \
  -F 'file=@/tmp/hello.txt;filename=smoke/hello.txt' \
  http://127.0.0.1:18889/upload

curl -fsS http://127.0.0.1:18889/list/smoke
curl -fsS http://127.0.0.1:18889/exists/smoke/hello.txt
curl -fsS http://127.0.0.1:18889/download/smoke/hello.txt
```

超时清理：

```bash
curl -fsS -X POST http://127.0.0.1:18889/execute \
  -H 'Content-Type: application/json' \
  -d '{"command":"sleep 3; echo never","timeout_seconds":0.2}'
```

预期：

```json
{"exit_code":124,"timed_out":true}
```

测试完成后删除 Claim：

```bash
kubectl -n md-agent-sandbox delete sandboxclaim/md-sandbox-smoke
```

WarmPool 会自动补充新的预热 Sandbox。

## 11. AgentScope Java 接入

### 11.1 Maven 依赖

```xml
<dependency>
    <groupId>io.agentscope</groupId>
    <artifactId>agentscope-extensions-sandbox-kubernetes</artifactId>
    <version>${agentscope-version}</version>
</dependency>
```

### 11.2 Filesystem 配置

```java
KubernetesFilesystemSpec sandbox = new KubernetesFilesystemSpec()
        .namespace("md-agent-sandbox")
        .warmPoolName("md-agent-pool")
        .workspaceRoot("/workspace")
        .fileApiBaseDir("/workspace")
        .serverPort(8888)
        .isolationScope(IsolationScope.SESSION);

HarnessAgent.Builder builder = HarnessAgent.builder()
        .name(agentName)
        .workspace(workspace)
        .model(model)
        .filesystem(sandbox);
```

### 11.3 连接方式

#### Router（生产推荐）

```java
sandbox.apiUrl("http://sandbox-router.agent-sandbox-system.svc.cluster.local:<router-port>");
```

Router 可以避免业务 Pod 依赖 `pods/portforward`。`<router-port>` 必须替换为实际 Router Service 端口。
Router 需要在集群中单独部署，`sandbox-with-extensions.yaml` 只安装 Controller 和 CRD 时通常不包含 Router。

#### Port-forward（单节点测试）

不配置 `apiUrl` 或 Gateway 时，AgentScope Java SDK 默认通过 Kubernetes port-forward 访问 Sandbox。该方式需要业务 Pod 具备：

```text
sandboxclaims: get/list/watch/create/delete
sandboxes: get/list/watch
pods: get/list
pods/portforward: create
```

仅限测试或单节点初期联调，生产建议切换 Router。

### 11.4 隔离与并发

首版建议：

```java
.isolationScope(IsolationScope.SESSION)
```

含义：

- 一个会话一个 Sandbox。
- 同一会话后续调用复用 Sandbox。
- 不同会话天然隔离。

如果改为 `USER`，同一用户多个会话共享 Sandbox，必须配置 `SandboxExecutionGuard`。

### 11.5 Fail-closed

代码类 Agent 必须满足：

```text
SANDBOX 可用 → 执行
SANDBOX 不可用 → 直接失败
```

禁止回落到业务 Pod 的 `LOCAL`。

### 11.6 用户身份

沙箱分区依赖 `RuntimeContext.userId`：

```java
RuntimeContext.builder()
        .userId(authenticatedUserId)
        .sessionId(sessionId)
        .build();
```

生产环境不能信任请求体中的 `userId`，必须使用 JWT subject 或可信渠道身份。

## 12. 升级 SOP

### 12.1 构建新 tag

不要覆盖正在使用的 tag：

```text
v2-java21
→ v3-java21
```

### 12.2 导入新镜像

Registry 模式直接推送。

K3s 模式：

```bash
docker save md-agent-sandbox-runtime:v3-java21 \
  | sudo k3s ctr images import -
```

### 12.3 更新 Template

修改 `sandbox-template.yaml` 中的 image 后：

```bash
kubectl apply -f sandbox-template.yaml
```

### 12.4 重建 WarmPool

确认没有业务 Claim：

```bash
kubectl -n md-agent-sandbox get sandboxclaims
```

删除并重建预热池：

```bash
kubectl -n md-agent-sandbox delete sandboxwarmpool/md-agent-pool --wait=true
kubectl apply -f sandbox-warmpool.yaml
```

### 12.5 验证新 Sandbox

重新执行第 10 节冒烟测试，并检查：

```bash
java -version
javac -version
mvn -version
```

验证通过后再删除旧镜像：

```bash
sudo k3s ctr images rm docker.io/library/md-agent-sandbox-runtime:v2-java21
```

## 13. 回滚 SOP

1. 将 `sandbox-template.yaml` 的 image 改回上一个已验证 tag。
2. `kubectl apply -f sandbox-template.yaml`。
3. 删除 WarmPool。
4. 重新应用 WarmPool。
5. 执行冒烟测试。

业务 Claim 存在时，不要直接重建 WarmPool，应先停止新请求并确认哪些 Claim 仍在使用。

## 14. RBAC

业务服务只需要在沙箱命名空间操作 Sandbox 资源：

```yaml
apiVersion: rbac.authorization.k8s.io/v1
kind: Role
metadata:
  name: md-agent-sandbox-client
  namespace: md-agent-sandbox
rules:
  - apiGroups: ["extensions.agents.x-k8s.io"]
    resources: ["sandboxclaims"]
    verbs: ["get", "list", "watch", "create", "delete"]
  - apiGroups: ["agents.x-k8s.io"]
    resources: ["sandboxes"]
    verbs: ["get", "list", "watch"]
  - apiGroups: [""]
    resources: ["pods"]
    verbs: ["get", "list"]
  - apiGroups: [""]
    resources: ["pods/portforward"]
    verbs: ["create"]
```

使用 Router 后可删除 `pods/portforward` 权限。

禁止使用 `cluster-admin`。

绑定到业务 ServiceAccount：

```yaml
apiVersion: rbac.authorization.k8s.io/v1
kind: RoleBinding
metadata:
  name: md-agent-sandbox-client
  namespace: md-agent-sandbox
subjects:
  - kind: ServiceAccount
    name: md-agent-platform
    namespace: md-agent-platform
roleRef:
  apiGroup: rbac.authorization.k8s.io
  kind: Role
  name: md-agent-sandbox-client
```

ServiceAccount 名称和业务命名空间按实际部署修改。

## 15. 安全基线

`SandboxTemplate` 必须满足：

- `runAsNonRoot: true`
- `runAsUser: 10001`
- `runAsGroup: 10001`
- `fsGroup: 10001`
- `allowPrivilegeEscalation: false`
- `readOnlyRootFilesystem: true`
- `capabilities.drop: ["ALL"]`
- `seccompProfile.type: RuntimeDefault`
- `automountServiceAccountToken: false`
- `/workspace` 使用 PVC
- `/tmp` 使用 EmptyDir
- 不挂业务 Secret
- 不挂 Docker Socket
- 不挂 HostPath

建议增加 NetworkPolicy：

- 只允许 Router 访问 Runtime 的 8888 端口。
- 默认禁止访问数据库、Redis、IAM 和业务 Pod。
- 如允许 GitLab、PyPI、npm，使用明确 CIDR 或代理。

## 16. 故障排查

| 现象 | 优先检查 | 处理 |
| --- | --- | --- |
| `ImagePullBackOff` | 镜像仓库、tag、架构 | 修正 image；本地镜像使用 `Never` |
| `ErrImageNeverPull` | containerd 中无镜像 | 重新 `k3s ctr images import` |
| 找不到 sandbox-router | 只安装了 extensions manifest | 单独部署 Router，或测试阶段使用 port-forward |
| Pod Running 但 Claim 不 Ready | readinessProbe | 检查 8888/healthz 和 Pod event |
| Sandbox `DependenciesNotReady` | Pod readiness | 等待探针，不要立即删除 |
| `/workspace` permission denied | UID/GID/fsGroup | 统一使用 10001 |
| Runtime 返回 500 | controller logs、Runtime logs | 先检查 API 响应类型和文件权限 |
| `upload` 500 | server schema | 确认 `bytes` 返回类型不是 `str` |
| Java 仍是 17 | WarmPool 未重建 | 删除并重建 WarmPool |
| `invalid target release: 21` | JAVA_HOME | 检查 `java -version` 和 Maven Java version |
| `UnsupportedClassVersionError` | Runtime JDK | 升级到 Java 21 |
| apt-get 卡住 | 软件源 | 使用企业/国内镜像并配置 Retry |
| 磁盘快速下降 | Docker cache、journal | `docker builder prune`、journal vacuum |
| port-forward 失败 | RBAC/Pod 状态 | 检查 `pods/portforward` 和 Pod Ready |
| 超时后进程残留 | Runtime 进程组 | 确认使用 `start_new_session` 并 killpg |

## 17. 清理 SOP

### 17.1 删除测试 Claim

```bash
kubectl -n md-agent-sandbox delete sandboxclaim/md-sandbox-smoke --ignore-not-found
```

### 17.2 删除 WarmPool

```bash
kubectl -n md-agent-sandbox delete sandboxwarmpool/md-agent-pool --wait=true
```

### 17.3 删除 Template 和 Namespace

仅在确认没有业务 Claim 后执行：

```bash
kubectl delete -f sandbox-template.yaml
kubectl delete namespace md-agent-sandbox
```

### 17.4 删除本地镜像

K3s：

```bash
sudo k3s ctr images rm docker.io/library/md-agent-sandbox-runtime:v2-java21
```

Docker：

```bash
docker rmi md-agent-sandbox-runtime:v2-java21
docker builder prune -af
```

### 17.5 系统缓存

```bash
sudo apt-get clean
sudo journalctl --vacuum-time=3d
sync
sudo sh -c 'echo 3 > /proc/sys/vm/drop_caches'
```

如果 Docker 没有运行中的容器，可临时停止 Docker：

```bash
sudo systemctl stop docker.socket docker.service containerd.service
```

恢复：

```bash
sudo systemctl start containerd
sudo systemctl start docker.socket docker.service
```

## 18. 验收清单

- [ ] Controller Pod Running
- [ ] 4 个 sandbox CRD 存在
- [ ] StorageClass 可用
- [ ] 镜像构建成功
- [ ] 镜像架构与节点一致
- [ ] `java -version` 为 21
- [ ] `javac --version` 为 21
- [ ] `mvn -version` 使用 Java 21
- [ ] SandboxTemplate 创建成功
- [ ] WarmPool Ready/Desired 一致
- [ ] Sandbox Pod 1/1 Running
- [ ] PVC Bound
- [ ] Claim Ready
- [ ] `/healthz` 200
- [ ] `/execute` 成功
- [ ] `/upload`、`/download`、`/list`、`/exists` 成功
- [ ] 超时返回 124 且进程组被清理
- [ ] Agent 业务 Pod 不执行 shell
- [ ] 无集群级 `cluster-admin`
- [ ] 沙箱不挂业务 Secret 和 SA Token
- [ ] 升级可回滚到上一镜像
- [ ] 删除 Claim 后 WarmPool 自动补池
- [ ] 卸载后没有未登记 PVC 和 Sandbox

## 19. 当前环境实测结果

当前单节点 K3s 已完成：

```text
SandboxTemplate/md-agent-runtime      Ready
SandboxWarmPool/md-agent-pool         1/1
Sandbox/md-agent-pool-bk8sr           Ready
Pod/md-agent-pool-bk8sr               1/1 Running
PVC/workspace-md-agent-pool-bk8sr     Bound 5Gi
Runtime image                         390.7 MiB
```

实测通过：

- `java -version` → OpenJDK 21.0.13.1
- `javac -version` → 21.0.13.1
- Maven Java version → 21.0.13.1
- `javac --release 21` 编译和运行成功
- `/execute`、文件上传、列表、下载和超时终止成功

## 20. 参考

- [AgentScope Sandbox 官方文档](https://java.agentscope.io/v2/zh/docs/harness/sandbox)
- [AgentScope Filesystem 官方文档](https://java.agentscope.io/v2/zh/docs/harness/filesystem)
- [Kubernetes SIG agent-sandbox](https://github.com/kubernetes-sigs/agent-sandbox)
- [Runtime Dockerfile](../../../agent-platform/sandbox-runtime/Dockerfile)
- [Runtime Server](../../../agent-platform/sandbox-runtime/server.py)

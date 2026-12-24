# Rancher 工具与 Portal K8s 工具的边界

> 代码位置：`agent-platform/md-agent-server/src/main/java/com/md/agentplatform/server/tool/container/`
> 配置模板：`EnvironmentDefaults#rancher()`

## 一、为什么分开

所有测试环境共用一个 Rancher 实例，并在该实例内通过 Kubernetes namespace 隔离；UAT/生产环境由
Portal 管理。Rancher 与 Portal 的地址、鉴权、目标集群定位和权限模型都不同，不能通过替换一个 URL 混用。

| 能力 | UAT / 生产：Portal | 测试：Rancher |
| --- | --- | --- |
| 环境分组 | `k8s` | `rancher` |
| 集群入口 | `k8s.url`，如 `https://.../kubernetes/global` | `rancher.url` + `rancher.clusterId` |
| 集群定位 | URL 本身定位 | `/k8s/clusters/{clusterId}` |
| 鉴权 | `Authorization: Bearer <k8s.token>` | `Authorization: Basic base64(rancher.token)` |
| 命名空间 | `k8s.namespace` | `rancher.namespace` |
| 组件列表 | `get-compute-component-list` | `rancher-get-compute-component-list` |
| 组件详情 | `get-component-detail` | `rancher-get-component-detail` |
| 组件 Pod | `get-component-pods` | `rancher-get-component-pods` |
| Pod 日志 | `get-pod-logs` | `rancher-get-pod-logs` |
| 更新镜像 | `update-component-image` | `rancher-update-component-image` |

两套实现不会自动回退。调用错误供应商的工具时，会因对应环境分组未配置而失败，不会把 Rancher API Key
发送给 Portal，也不会把 Portal token 发送给 Rancher。

Rancher 的 `rancher.token` 是 API Key 的完整 `accessKey:secretKey` 形式。工具只把它编码为 Basic Auth，
不会写入日志、返回值或错误信息。集群代理仍返回标准 Kubernetes 对象，所以列表、详情、Pod、日志和
Strategic Merge Patch 的展示与更新语义和 Portal 工具保持一致。

`RancherClient` 在发出 HTTP 请求前强制检查 path 包含当前环境绑定的
`/namespaces/{rancher.namespace}/`。五个 Rancher 工具没有使用 `/v3/clusters`、`/v3/projects`、
节点、Namespace 列表等集群级接口；即使后续代码误传 `/api/v1/nodes` 一类路径，也会在客户端被拒绝，
不会携带公共 Rancher API Key 发出请求。

## 二、环境配置

启动时 `EnvironmentSeeder` 会新增内置 `rancher` 分组模板，不会覆盖已有分组和值。由于平台的环境值
属于“分组实例”，同一 Rancher 下应**按 namespace 建立多个 `rancher` 实例**，再让每个测试环境绑定
自己的实例。各实例的 `url` / `token` / `clusterId` 填同一套公共 Rancher 连接信息，
`namespace` 必须是该环境独占的 namespace；工具调用仍只需传 `environment`，由实例绑定自动解析出
对应 namespace，模型无法跨环境指定另一个 namespace。

| key | 必填 | 说明 |
| --- | --- | --- |
| `url` | 是 | Rancher 根地址，不带 `/v3` 或 `/k8s/clusters` |
| `token` | 是 | Rancher API Key，格式 `accessKey:secretKey` |
| `clusterId` | 是 | 目标集群 ID，如 `local` 或 `c-m-xxxxx` |
| `namespace` | 是 | 目标业务命名空间，工具参数不能覆盖 |
例如实例 `rancher-saas-test` 绑定 `cameroon-test` 环境，值均为占位符：

```yaml
rancher / rancher-saas-test:
  url: https://rancher-test.example.com
  token: ${RANCHER_API_KEY}
  clusterId: local
  namespace: saas-test-ns
```

测试 Rancher 与 CMR 镜像仓库完全隔离：喀麦隆 CMR 是 opco 本地仓库，Rancher 读取不到其中的镜像。
Rancher 分组只保存上面 4 个连接键，不声明、不读取任何 CMR 镜像仓库字段。

当前分组模型没有跨实例继承字段：如果为多个 namespace 建多个 `rancher` 实例，公共的连接字段需要
在各实例分别保存；这是平台实例配置模型的现状，不改变“同一 Rancher、按 namespace 隔离”的运行时语义。

## 三、工具发现与 Agent 绑定

五个工具都标注 `@PlatformTool`，启动后自动进入平台工具目录，Spring 默认 bean 名如下：

| 工具名 | bean 名 | 权限 |
| --- | --- | --- |
| `rancher-get-compute-component-list` | `rancherGetComputeComponentList` | 只读 |
| `rancher-get-component-detail` | `rancherGetComponentDetail` | 只读 |
| `rancher-get-component-pods` | `rancherGetComponentPods` | 只读 |
| `rancher-get-pod-logs` | `rancherGetPodLogs` | 只读 |
| `rancher-update-component-image` | `rancherUpdateComponentImage` | 写，需审批/权限规则；`image` 取 CICD 产出 |

代码实现不会自动修改线上 Agent、Skill 或权限规则。要让部署 Agent 实际可见，管理员还需在控制面为
Rancher 测试工具建立工具组（或直接绑定到对应 Agent/Skill），并在提示词中规定：

- 测试/Rancher 环境使用 `rancher-*`；
- UAT/生产 Portal 环境继续使用原有工具；
- `rancher-update-component-image` 是写工具，遵守与原 `update-component-image` 相同的确认和审批边界。

## 四、与 CMR 镜像仓库的边界

`get-image-projects`、`get-image-repositories`、`get-image-artifacts` 访问的是 CMR Integration API，
只适用于 UAT/生产的 Portal 环境（`k8s` 分组，Bearer Token 取 `k8s.token`）。CMR 是 opco 本地仓库，
与测试 Rancher 相互隔离：绑定 `rancher` 分组的环境调用这三个工具会被直接拒绝，并提示 Rancher 镜像
来自 CICD，不会读取 Rancher API Key，也不会回退到任何 CMR 凭据。

Rancher 测试环境的镜像由 CICD 流水线 `docker build` 产出，流水线输出的是完整镜像引用
（如 `registry.example.com/team/app:135` 或 `@sha256:<digest>`）。`rancher-update-component-image`
的必填参数是 `image`（完整目标镜像引用），不再有 `registryProject` / `repository` / `tag`，
也不做 CMR 制品校验：

需要从 GitLab 流水线定位镜像时，先用 `gitlab-pipelines` 按分支/提交找到 pipeline，
再用 `gitlab-pipeline-images` 读取构建 Job 日志并提取 `docker build/tag/push` 输出的完整镜像引用；
`gitlab-pipeline-detail` 仍用于从镜像反查流水线对应的精确 commit。

1. 读取工作负载当前容器镜像并确认 `resourceVersion`；
2. 将容器镜像替换为传入的完整引用（允许与旧镜像不同仓库/仓库地址）；
3. 使用带 `resourceVersion` 的 Strategic Merge Patch 更新；
4. PATCH 后重新 GET 核对目标镜像。

Portal 的 `update-component-image` 行为不变：仍先向 CMR 校验制品 tag，再只替换当前镜像的 tag。

## 五、实现与验证

- `RancherClient`：解析当前环境绑定的 `rancher` 实例、拼接 `/k8s/clusters/{clusterId}`、Basic Auth、
  强制 namespace 路径、错误脱敏与超时。
- `RancherGet*` / `RancherUpdateComponentImage`：五个独立 Agent 工具。
- `RancherImageClient`：Rancher 环境的工作负载读取、补丁和复查。
- `RancherToolFormatter`：复用现有 Kubernetes 对象格式化，只改工具前缀和响应来源。

本地测试全部使用临时 HTTP 桩和假 token，不连接真实 Rancher/Portal/CMR：

```powershell
mvn -pl agent-platform/md-agent-server -am `
  "-Dtest=RancherToolsTest,ImageRegistryClientTest,KubernetesImageClientTest,ImageToolsTest,EnvironmentDefaultsTest" `
  "-Dsurefire.failIfNoSpecifiedTests=false" test
```

覆盖 Rancher 代理路径、Basic Auth、Portal 配置隔离、namespace 级路径强制、Pod 的 `/api/v1` 路径、
日志查询、多容器写前拦截、PATCH 后 GET 复查、读写标记、Rancher 环境拒绝 CMR 查询、CICD 完整镜像
引用校验，以及既有 Portal 工具回归。

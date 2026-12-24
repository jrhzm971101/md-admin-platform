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
| `imageRegistryUrl` | 更新/镜像查询时 | CMR 控制台根地址或完整 Integration API 前缀 |
| `imageRegistryNamespace` | 更新/镜像查询时 | CMR Integration API namespace，如 `cmr` |
| `imageRegistryIntegration` | 否 | 默认 `harbor` |
| `imageRegistryToken` | 更新/镜像查询时 | CMR 的独立 Bearer Token |

例如实例 `rancher-saas-test` 绑定 `cameroon-test` 环境，值均为占位符：

```yaml
rancher / rancher-saas-test:
  url: https://rancher-test.example.com
  token: ${RANCHER_API_KEY}
  clusterId: local
  namespace: saas-test-ns
  imageRegistryUrl: https://cmr.example.com
  imageRegistryNamespace: cmr
  imageRegistryIntegration: harbor
  imageRegistryToken: ${CMR_TOKEN}
```

`imageRegistryToken` 与 Rancher API Key 分开，避免把 Rancher 凭据发送到 CMR 站点。不执行镜像更新或
CMR 查询的测试环境可以不填四个镜像仓库键。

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
| `rancher-update-component-image` | `rancherUpdateComponentImage` | 写，需审批/权限规则 |

代码实现不会自动修改线上 Agent、Skill 或权限规则。要让部署 Agent 实际可见，管理员还需在控制面为
Rancher 测试工具建立工具组（或直接绑定到对应 Agent/Skill），并在提示词中规定：

- 测试/Rancher 环境使用 `rancher-*`；
- UAT/生产 Portal 环境继续使用原有工具；
- `rancher-update-component-image` 是写工具，遵守与原 `update-component-image` 相同的确认和审批边界。

## 四、CMR 镜像查询的复用

`get-image-projects`、`get-image-repositories`、`get-image-artifacts` 访问的是 CMR Integration API，
不访问 Portal 或 Rancher 集群代理，因此不复制三个工具。CMR 客户端按环境的配置选择凭据：

1. `k8s` 分组配置了镜像仓库信息时，沿用 `k8s.token`，UAT/生产行为不变；
2. 否则使用 `rancher` 分组的 `imageRegistryToken`；
3. 两边都没有镜像仓库配置时返回明确的未配置错误。

镜像写入仍按集群供应商分开：Portal 用 `update-component-image`，Rancher 用
`rancher-update-component-image`。两者都先验证 CMR 制品 tag，再读取工作负载、检查容器/仓库、
使用带 `resourceVersion` 的 Strategic Merge Patch，并在写后重新 GET 核对。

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
日志查询、多容器写前拦截、PATCH 后 GET 复查、读写标记、CMR Rancher 凭据选择，以及既有 Portal 工具回归。

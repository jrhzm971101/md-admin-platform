# K8s 镜像查询与更新工具

> 代码位置：`agent-platform/md-agent-server/src/main/java/com/md/agentplatform/server/tool/container/image/`
> 工作流技能：`.codex/skills/k8s-image-update/SKILL.md`

## 一、能力

| 工具 | 行为 | 读/写 |
| --- | --- | --- |
| `get-image-projects` | 查询指定环境的 CMR ImageRegistry 项目 | 只读 |
| `get-image-repositories` | 按 CMR 项目查询镜像仓库 | 只读 |
| `get-image-artifacts` | 按项目、仓库查询制品及 tag | 只读 |
| `update-component-image` | 校验制品后更新一个容器镜像的 tag | 写入 Portal Kubernetes（UAT/生产） |

### 工具组激活

平台数据库中的 `k8s_tool_group` 绑定激活技能 `activate-k8s-tools`。该技能加载后会激活组内全部八个
工具，除原有四个工作负载/Pod/日志工具外，还包括上述四个镜像工具。新增成员的 bean 名必须与 Spring
默认 bean 名一致：

| 工具名 | 工具 bean |
| --- | --- |
| `get-image-projects` | `getImageProjects` |
| `get-image-repositories` | `getImageRepositories` |
| `get-image-artifacts` | `getImageArtifacts` |
| `update-component-image` | `updateComponentImage` |

`activate-k8s-tools` 的正文必须同时描述原有只读能力和新增镜像发布流程，并保留
`readOnly=false` 的写入/审批边界。平台 Skill 内容以数据库为唯一来源，不通过本地 `SKILL.md` 自动加载。

查询接口沿用 CMR Console 的 Integration API：

```text
GET /integrations/v1alpha1/namespaces/{cmrNamespace}/projects?includeType=ImageRegistry
GET /integrations/v1alpha1/namespaces/{cmrNamespace}/integrations/{integration}/projects/{project}/repositories
GET /integrations/v1alpha1/namespaces/{cmrNamespace}/integrations/{integration}/projects/{project}/repositories/{repository}/artifacts
```

项目名、仓库名、制品 ID 与 tag 分开处理。制品 `metadata.name` 作为 `id` 返回；可部署 tag 来自
`spec.properties.tags[].name`。用户必须从返回的 tags 中选值，不能用制品 ID 猜 tag。

## 二、环境配置

四个工具都传 `environment`，不从参数接收 token。UAT/生产的 Portal 环境沿用 `k8s` 分组，并在已有
`url` / `namespace` / `token` 之外增加：

| key | 必填 | 示例 | 说明 |
| --- | --- | --- | --- |
| `imageRegistryUrl` | 是 | `https://cmr-k8s.mindigitaltech.com` | CMR 站点根地址，也接受完整的 `/integrations/v1alpha1/namespaces` 前缀 |
| `imageRegistryNamespace` | 是 | `cmr` | CMR Integration API 的 namespace，不是 Kubernetes namespace |
| `imageRegistryIntegration` | 否 | `harbor` | ImageRegistry 类型 integration；留空默认 `harbor` |

`k8s.url`、`k8s.namespace`、`k8s.token` 继续用于 Kubernetes 本身。例如：

```yaml
# 环境目录 → cameroon-uat → k8s
k8s:
  url: https://cmr-uat-k8s.example.com/kubernetes/global
  namespace: cmr-uat
  token: ${K8S_TOKEN}
  imageRegistryUrl: https://cmr-k8s.example.com
  imageRegistryNamespace: cmr
  imageRegistryIntegration: harbor
```

启动播种会为内置 `k8s` 分组补齐新的键声明，但**不会替已有环境生成或回填值**。升级后请在环境管理页为实际用到的环境补上三项。`imageRegistryUrl` 不直接从 `k8s.url` 推导：集群查询网关与 CMR 控制台可能不是同一主机或前缀。

测试 Rancher 环境与 CMR 仓库完全隔离（喀麦隆 CMR 是 opco 本地仓库，Rancher 读取不到其中的镜像），
`rancher` 分组不声明任何镜像仓库字段。绑定 `rancher` 分组的环境调用三个 `get-image-*` 工具会被直接
拒绝并说明原因。Rancher 的镜像由 CICD 流水线 `docker build` 产出，写入工具
`rancher-update-component-image` 直接接收 CICD 输出的完整镜像引用 `image`（含仓库与 tag/digest），
不查询 CMR、不做 `requireArtifact` 校验；`update-component-image` 只用于 Portal。完整边界和配置见
[rancher-tools.md](rancher-tools.md)。

HTTP 请求只使用 `Authorization: Bearer <k8s.token>`。不再需要浏览器 Cookie，也不把 token 写入日志、工具输出或错误文本。401/403 时由管理员在环境配置中更新 token 或授权。

## 三、更新语义

`update-component-image` 支持：

- `deployment`（默认）
- `statefulset`
- `daemonset`
- `cronjob`

直接修改 Pod、Job 或 ReplicaSet 的镜像没有稳定的期望状态意义，因此不开放。CronJob 只影响后续创建的任务，不修改已经运行的 Pod。

执行顺序：

1. 工具用状态、项目、仓库、tag 调用 CMR artifacts 接口最多扫描配置页数，确认 tag 确实属于该仓库。
2. 用环境 `k8s.url` / `namespace` / `token` GET 目标工作负载，取得 `resourceVersion` 和目标容器当前镜像。
3. 多容器必须显式传 `container`；单容器省略时自动选择。只修改普通 `containers`，不改 `initContainers`。
4. 保留当前镜像地址，只替换 tag。当前仓库名与 `repository` 不一致就拒绝，不能用该工具跨仓库迁移镜像。
5. 发送 `application/strategic-merge-patch+json`：

```json
{
  "metadata": {
    "resourceVersion": "<读取时的版本>"
  },
  "spec": {
    "template": {
      "spec": {
        "containers": [
          {
            "name": "<container>",
            "image": "<当前镜像仓库>:<新 tag>"
          }
        ]
      }
    }
  }
}
```

容器列表按 `name` 合并，因此请求只含目标容器，不会覆盖其它容器、env 或 resources。`resourceVersion`
作为并发前提：读取后对象被其他操作改动时 Kubernetes 返回 409，工具不会自动覆盖或重试。

6. PATCH 成功后再 GET 一次，确认读回的镜像就是目标值。即使到这里成功，也只表示期望状态已经写入；Pod 替换、拉镜像与就绪由 Kubernetes 控制器异步完成，应再用 `get-component-detail` 查看滚动状态。

当前镜像已经是目标 tag 时返回 `changed=false`，不发 PATCH。

## 四、审批边界

三个查询工具标记 `readOnly=true`；`update-component-image` 标记 `readOnly=false`。平台管理员可在权限规则中把
`update-component-image` 配成 `ASK`，并由现有工具审批流显示环境、工作负载、容器和镜像变更。工具本身不提供绕过审批的开关。

写操作前应确认环境、工作负载类型、组件名、容器、旧镜像、完整目标镜像和 CMR 项目/仓库。Skill 中规定生产、批量、目标含糊时再次确认，且禁止通过 shell/HTTP 绕过被拒绝的审批。

## 五、分页与配置

运行参数位于 `agent-platform.runtime.tools.image-registry`：

| 参数 | 默认 | 说明 |
| --- | --- | --- |
| `page-size` | `100` | 传给 `itemsPerPage`，也是返回的分页步长 |
| `max-pages` | `20` | 写前按 tag 校验制品时最多扫描页数；超过就中止写操作 |
| `timeout-ms` | `15000` | CMR 与 Kubernetes 请求连接/读取超时 |
| `max-error-body-chars` | `500` | 错误响应摘要上限，避免把大段 HTML/JSON 塞进模型上下文 |

项目、仓库、制品列表返回 `pagination.page/pageSize/totalItems/hasMore`。用户没有给明确 tag 时，Agent 应
列出候选让用户选，而不是自行推断“最新”。

## 六、代码与测试

- `ImageRegistryClient`：CMR 查询、环境凭据、分页、tag 存在性校验。
- `KubernetesImageClient`：工作负载读取、容器选择、仓库/tag 校验、带版本 PATCH 与复查。
- `GetImageProjects` / `GetImageRepositories` / `GetImageArtifacts`：三个只读 Agent 工具。
- `UpdateComponentImage`：审批感知的写工具。

测试使用本地 HTTP 桩，不连接真实 CMR 或 Kubernetes，也不使用真实凭据：

```powershell
mvn -pl agent-platform/md-agent-server -am `
  "-Dtest=ImageRegistryClientTest,KubernetesImageClientTest,ImageToolsTest" `
  "-Dsurefire.failIfNoSpecifiedTests=false" test
```

覆盖面包括 Integration API 路径和 namespace、环境 token 注入且不回显、三级查询解析、制品翻页查 tag、
多容器拦截、仓库不一致拦截、PATCH 只发送目标容器、resourceVersion 冲突不重试、PATCH 后 GET 复查，
以及 AgentScope 注册和写工具权限标记。

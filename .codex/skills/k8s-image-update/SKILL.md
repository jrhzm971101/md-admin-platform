---
name: k8s-image-update
description: 在指定环境查询 CMR 镜像项目、仓库和制品，并在确认后安全更新 Kubernetes 工作负载的镜像 tag。用户提到查镜像、查制品、发版换镜像、更新部署镜像、回滚镜像 tag 时使用。
---

# K8s 镜像查询与更新

用平台注册的四个工具完成可追溯的镜像发布链路。环境、工作负载名和用户意图不完整时先问清楚；不要猜生产环境、项目或 tag。

## 工具

| 步骤 | 工具 | 作用 |
| --- | --- | --- |
| 1 | `get-image-projects` | 查询指定环境的 CMR 镜像项目 |
| 2 | `get-image-repositories` | 按项目查询镜像仓库 |
| 3 | `get-image-artifacts` | 按项目和仓库查询制品 tag |
| 4 | `update-component-image` | 校验制品后替换工作负载中一个容器的镜像 tag |

四个工具都只从环境目录的 `k8s` 分组读取连接信息和 token。不得让用户把 token、Cookie 发到聊天里，不得把这些凭据写入参数、文件或命令，也不得绕过工具直接拼 `kubectl patch` 或 `curl`。

## 查询流程

1. **确定环境与变更对象**
   - 明确 `environment`、Kubernetes 工作负载 `component`。
   - 用户没有指定容器时，先用 `get-component-detail` 读取工作负载；只有单容器才能自动选择，多容器必须确认 `container`。
   - 从当前镜像地址提取镜像仓库名：去掉 `@sha256:...` 后，再去掉最后一个 `/` 后面的 `:tag`。不要按第一个冒号切分，镜像仓库端口里也可能有冒号。

2. **查项目**
   - 调用 `get-image-projects(environment, page=1)`。
   - 按 `name` 精确匹配用户给定的项目，或匹配当前镜像地址中仓库前面的项目路径。
   - `hasMore=true` 时翻页；能唯一确定就继续，不能唯一确定就把候选项目列给用户选。
   - 记住返回项目的 `name` 和 `integration`。后续工具使用该环境配置的 integration，不要把示例里的 `mtn`、`harbor` 写死到其他环境。

3. **查仓库**
   - 调用 `get-image-repositories(environment, project, page=1)`。
   - 更新现有工作负载时，优先按当前镜像地址里的仓库名精确匹配；用户要查仓库时可筛选并总结。
   - 有分页就翻到找到目标或 `hasMore=false`。返回仓库 `name` 是后续 `repository` 参数，不是显示名或地址。

4. **查制品**
   - 调用 `get-image-artifacts(environment, project, repository, page=1)`。
   - 用户指定目标 tag 时，只在返回的 `tags` 中精确查找；`id` 不能当成 tag 拼到镜像后，除非它也确实出现在该制品的 `tags` 里。
   - 用户只说“最新版”或未给 tag 时，列出当前页/后续页的候选 tag，让用户明确选择；不要按 ID 大小、创建时间字符串或前缀自行猜测“最新”。
   - 找不到就说明已查范围并停止，不要构造一个看起来合理的 tag。

## 写入前确认

在调用 `update-component-image` 前，向用户展示并确认这组确定性信息：

- 环境 `environment`
- 工作负载类型与名称，例如 `deployment/risk-web`
- 容器名
- 当前完整镜像 `previousImage`
- 新 tag，以及保留仓库后的完整目标镜像
- CMR 项目与仓库

只有用户已经明确要求对指定对象、指定 tag 执行更新，且上述信息都能唯一核对时，才调用写工具。生产环境、批量更新、用户意图含糊或目标镜像与当前仓库不一致时，必须再次确认；不要批量循环调用。

调用：

```text
update-component-image
  environment=<环境>
  resource=deployment|statefulset|daemonset|cronjob
  component=<工作负载名>
  container=<容器名>
  registryProject=<项目名>
  repository=<仓库名>
  tag=<制品 tags 中的一个 tag>
```

工具保留容器当前镜像地址，只替换 tag。它不会切换到另一个仓库；如果当前镜像仓库与 `repository` 不一致就必须停止，不能把仓库名参数当跨仓库迁移手段。

`update-component-image` 是写工具，可能触发平台审批。审批提示和工具参数应让审批人看到完整变更范围。不要通过其他 shell、HTTP 或数据库工具绕开被拒绝的审批。

## 写入后核对

- `changed=true`：工具已用带 `resourceVersion` 的 Strategic Merge Patch 更新并重新 GET 核对。再调用 `get-component-detail` 查看工作负载镜像与副本状态，并告知用户滚动发布仍在由控制器异步完成；不要仅凭 PATCH 请求返回就宣称 Pod 全部就绪。
- `changed=false`：容器已经是目标镜像，没有发出写请求。
- `HTTP 409`：读取后发生了并发修改，本次没有覆盖。重新读取当前镜像与副本状态，重新确认后再更新，不要盲目重试或加大权限。
- `HTTP 401/403`：说明该环境 `k8s.token` 失效或缺少权限，请管理员在环境配置中更新/授权；不要要求用户在聊天中粘贴新凭据。
- 制品校验失败：回到第 4 步查 CMR，不能跳过校验直接写 Kubernetes。

## 最小示例

用户：“把 cameroon-uat 的 risk-web 发到 135。”

1. 查项目和仓库，核对当前 deployment 的容器与仓库。
2. 查制品，确认 `135` 出现在目标仓库某个制品的 `tags` 中。
3. 展示 `environment=cameroon-uat`、`deployment/risk-web`、容器名、`旧镜像 → 新镜像`并确认。
4. 调用一次 `update-component-image`。
5. 用 `get-component-detail` 复查镜像，报告 PATCH/复查结果及滚动状态。

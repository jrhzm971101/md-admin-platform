# MD Platform 应用发布包

这是一个只包含应用服务的便携发布包。Nacos、MySQL、Redis、Elasticsearch、
TOS 和 Agent Sandbox Controller 等基础环境由目标集群提供。

## 包内容

```text
artifacts/jars/          IAM、Gateway、Agent、Personnel 可执行 JAR
frontend/html/           门户、Agent、Data Hub、Personnel 静态站点
docker/                  Java 与前端 Dockerfile
k8s/                     按服务拆分的 Deployment、Service 清单
config/runtime.env       Secret 与部署参数
scripts/                 init 与每个服务独立的部署脚本
```

## 前置条件

- Kubernetes 集群可正常执行 `kubectl`。
- 目标节点已安装 Docker；如果 K8s 使用 containerd，则还需要 `nerdctl` 或 `ctr`。
- 集群已有 Nacos、MySQL、Elasticsearch、TOS 和 Agent Sandbox Controller。
- 如果在本机无法直接拉取基础镜像，请提前准备：
  - Java 应用：`m.daocloud.io/docker.io/library/eclipse-temurin:21-jre`
  - 前端：`m.daocloud.io/docker.io/library/nginx:1.27-alpine`

如果目标服务器可以直接访问 Docker Hub，可覆盖：

```bash
JAVA_BASE_IMAGE=eclipse-temurin:21-jre
NGINX_BASE_IMAGE=nginx:1.27-alpine
```

## 首次部署

解压后进入目录：

```bash
cp config/runtime.env.example config/runtime.env
vi config/runtime.env
sudo bash scripts/init.sh
```

必须替换 `runtime.env` 中的 `REPLACE_ME`，并确认：

- `PUBLIC_ORIGIN` 是目标服务器访问地址。
- `MYSQL_HOST / MYSQL_PORT` 能解析到现有 MySQL。
- `NACOS_SERVER_ADDR` 能从应用 Pod 内访问。
- Nacos 配置中的服务名与目标集群一致。

`init.sh` 只创建应用 Namespace、RBAC 和共享 Secret，不导入或修改 Nacos 配置。

## 分服务发布

首次完成 init 后，每个服务独立构建和发布，只更新自己的镜像和清单：

```bash
sudo bash scripts/deploy-iam.sh
sudo bash scripts/deploy-gateway.sh
sudo bash scripts/deploy-agent.sh
sudo bash scripts/deploy-personnel.sh
sudo bash scripts/deploy-frontend.sh
```

未来单个服务修改后，只执行对应脚本。例如：

```bash
sudo bash scripts/deploy-agent.sh
```

## 默认组件

| 组件 | 默认状态 | NodePort |
| --- | --- | --- |
| md-iam | 启动 | Service 内部 9090 |
| md-gateway | 启动 | Service 内部 18080 |
| md-agent-platform | 启动 | Service 内部 9091 |
| md-personnel-platform | Deployment 保留，replicas=0 | 9130 |
| md-frontend | 启动 | 30981 |

## 常用参数

```bash
IMAGE_TAG=v20261211
BUILD_PERSONNEL=true
```

每个服务脚本会等待自己的 Rollout 完成。Nacos、MySQL、Elasticsearch、
TOS 和 Sandbox 配置由你自行维护。

## 回滚

```bash
kubectl -n md-admin-platform rollout undo deployment/md-agent-platform
kubectl -n md-admin-platform rollout undo deployment/md-frontend
kubectl -n md-admin-platform rollout undo deployment/md-gateway
kubectl -n md-admin-platform rollout undo deployment/md-iam
```

数据库结构、Nacos 配置和基础中间件不在本包内。

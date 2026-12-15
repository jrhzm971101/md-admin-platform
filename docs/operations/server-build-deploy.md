# 服务器端拉代码、Maven 编译与部署

后端服务不再从本地上传约 `239MB` 的 Agent JAR。服务器只拉取已推送到 GitHub
的提交，使用持久化 Maven 缓存低内存编译，再通过 containerd 构建镜像并更新
Deployment。

## 首次准备

服务器需要：

- Git
- JDK 21（必须安装 JDK，而不是只有 JRE；Ubuntu 包为 `openjdk-21-jdk-headless`）
- `curl`、`unzip`
- `/apps/md-admin-platform` 可写
- Kubernetes 和 containerd 权限

仓库已提供 Maven Wrapper，不需要在系统安装 Maven。首次构建会从阿里云镜像
下载 Maven 和项目依赖，后续构建复用：

```text
/apps/md-admin-platform/build/maven/repository
```

## 使用方式

将脚本安装到服务器：

```bash
sudo install -o root -g root -m 0755 \
  deploy/ops/server-build-deploy.sh \
  /usr/local/sbin/md-server-build-deploy.sh
```

只部署已推送提交：

```bash
/usr/local/sbin/md-server-build-deploy.sh md-agent-platform main
/usr/local/sbin/md-server-build-deploy.sh md-gateway main
/usr/local/sbin/md-server-build-deploy.sh md-iam main
```

脚本流程：

1. 使用普通浅克隆获取源码，通过轻量 `ls-remote` 比较远端提交；只有本地缺少
   新提交时才 fetch，检出具体 commit，网络抖动会按退避策略重试；
2. 使用 Maven Wrapper 和阿里云镜像；
3. 以 `-Xmx384m`、Serial GC、单线程、`nice` 低优先级增量编译；
4. 跳过测试执行及测试代码编译；
5. 基于 `md-agent-sandbox-runtime:v2-java21` 构建镜像；
6. 镜像默认标签为 `build-<commit>`；
7. 更新对应 Deployment 并等待 rollout 完成。

## 常用参数

```bash
# 指定 commit 或 tag
/usr/local/sbin/md-server-build-deploy.sh md-agent-platform a49be9f

# 自定义镜像标签
/usr/local/sbin/md-server-build-deploy.sh md-agent-platform main v20261215-build

# 只构建镜像，不部署
MD_SKIP_DEPLOY=1 /usr/local/sbin/md-server-build-deploy.sh md-agent-platform main

# 需要时执行全量 clean 构建
MD_CLEAN_BUILD=1 /usr/local/sbin/md-server-build-deploy.sh md-agent-platform main
```

## 边界

- 服务器只构建已经 push 的提交，不承接未提交代码；
- 测试仍应在本地或 CI 执行；
- 前端静态包仅约 `1.4MB`，继续本地上传更简单；
- 构建日志保存在 `/apps/md-admin-platform/build/logs/`；
- 不要删除 `/apps/md-admin-platform/build/maven/repository`，否则会重新下载依赖。

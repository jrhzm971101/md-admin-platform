# 2026-12-03 前端从后端仓库拆出

## 调整

前端不再放在 `md-admin-platform` 内，统一迁移到独立目录与 Git 仓库：

```text
D:\jinran\code\md-platform-frontends
├── md-portal-homepage
├── agent-contro-plane
├── md-data-hub
├── personnel-web
├── Dockerfile
└── docker-compose.yml
```

## 后端仓库

- 删除 `agent-platform/agent-contro-plane` 前端源码。
- 后端仓库不再包含 npm workspace、前端 Dockerfile、Nginx 配置或 SPA 源码。
- 文档只保留前端独立仓库的位置说明。

## 前端仓库

- 根 npm workspace 统一管理四个 SPA。
- 门户仍是唯一登录入口。
- Personnel 不包含登录页，只复用共享登录态维护用户、成员、角色和权限。
- 门户开发代理 `/agent`、`/data`、`/personnel`，四个 SPA 同 origin。
- 一次 Docker build 生成一个 Nginx 镜像，包含四个静态站点。

## 文档同步

- 架构说明、RBAC 管理端位置和 k8s 页面路由表均改为独立前端仓库。
- 后端仓库只描述前端仓库位置，不再暗示 SPA 源码位于 Maven 模块内。

## 验证

- 独立前端仓库四个应用生产构建通过。
- 四个应用测试共 333 个通过：Portal 42、Agent 198、Data 92、Personnel 1。
- 当前机器没有 Docker CLI，统一 Nginx 镜像未在本机实际构建。

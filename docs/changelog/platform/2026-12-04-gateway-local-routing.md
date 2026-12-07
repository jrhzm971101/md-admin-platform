# 2026-12-04 Gateway 本地路由与前端统一入口

## 背景

前端开发服务器此前直接代理到 IAM、Agent、Data 和 Personnel 端口，Gateway 虽然启动，
但没有承接真实请求，导致本地联调与生产链路不一致。

## 修改

- Gateway 的 local 默认路由改为：
  - IAM -> `http://localhost:9090`
  - Agent -> `http://localhost:9091`
  - Data -> `http://localhost:9092`
  - Personnel -> `http://localhost:9130`
- 上述地址仍可通过 `MD_GATEWAY_*_URI` 覆盖。
- prod 继续由 Nacos 配置、k8s Service DNS 或环境变量覆盖 uri。
- 前端开发代理统一指向 `http://localhost:8080`，业务后端端口不再暴露给浏览器代理。

## 鉴权边界

Gateway 是前端请求的认证入口：登录白名单、JWT 验签、过期/注销校验和平台准入都在网关完成，
并向下游透传原 `Authorization`。下游服务继续验签属于纵深防御；资源级权限仍由业务平台负责。

## 影响

- 本地可通过 Gateway 复现生产的路由和权限链路。
- 不再需要在部署时额外修改前端请求路径。
- 新增平台接口时，前端代理与 Gateway 路由必须同时维护对应的一级前缀。

## 验证结果

- `mvn -pl md-gateway -am -DskipTests package`：通过。
- Gateway 启动日志确认四条路由均指向 local 后端端口。
- `POST /api/auth/login` 经 Gateway 登录成功。
- 携带 JWT 经 Gateway 访问 IAM、Agent、Data、Personnel：200。
- 不携带 JWT 访问 Agent 受保护接口：401。

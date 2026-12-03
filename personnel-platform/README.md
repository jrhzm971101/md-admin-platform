# personnel-platform

人事/管理平台，业务平台③。平台编码、服务名、页面路径和接口前缀统一为：
`personnel`、`personnel-platform`、`/personnel/`、`/personnel-platform/**`；
后端采用与 data/agent 一致的 `model/server/bootstrap` 三层结构。

用户、平台成员、角色和权限的管理页面位于统一门户 `md-portal-homepage` 的
`/personnel/` 路由，复用门户登录态；本模块负责 Personnel 领域 API 与后续业务扩展。

> 命名说明：聚合父工程是 `md-admin-platform`，业务子模块和平台编码统一使用
> `personnel`，避免模块名与父工程名称冲突。

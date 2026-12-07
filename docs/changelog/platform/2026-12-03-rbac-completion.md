# 2026-12-03 RBAC 管理与 MyBatis-Plus 改造

## 目标

在已有 JWT 和平台成员基础上，完成可运营的 RBAC 闭环，并将 md-iam 数据访问统一切换到 MyBatis-Plus。

## 后端

- 修复用户管理接口被 `SUPER_ADMIN/ADMIN` 注解提前拦截的问题，改为 Personnel 权限码判断。
- 全局 `ADMIN` 不再自动获得 Personnel 用户管理权限。
- 普通 Personnel 管理员不能创建或修改全局 `ADMIN/SUPER_ADMIN` 账号。
- 补齐权限目录 CRUD、自定义角色删除、内置角色/权限保护。
- 新增平台成员时原子写入成员关系、默认角色和权限版本。
- 移除平台成员时同时清理该平台全部角色关联。
- 用户角色、角色权限、成员变更均递增 `permission_version` 并写入 `permission_event`。
- `GET /iam/users/{id}/access` 支持按平台校验读取权限，并返回用户已加入的平台列表。
- md-iam 引入 `mybatis-plus-spring-boot3-starter 3.5.14`。
- 新增用户、平台成员、角色、权限、刷新票、黑名单、权限事件实体与 Mapper。
- 复杂联表查询集中到 `RbacQueryMapper`，简单 CRUD 使用 BaseMapper/Lambda Wrapper。
- md-iam 源码中不再使用 `JdbcTemplate`。
- 增加 `RbacAccessGuardTest`，覆盖全局 ADMIN 隔离、Personnel 权限、平台范围隔离和超级管理员旁路。

## 前端

- 不新增独立登录页。
- 在现有 `md-portal-homepage` 增加 `/personnel/` 路由：
  - `/personnel/users`
  - `/personnel/roles`
  - `/personnel/permissions`
- 复用门户 `md.token`、`md.refresh`、`/api/auth/me` 和 401 单飞换票逻辑。
- 使用现有设计令牌和原生控件，不引入 Element Plus。
- 支持在 `personnel / agent / data` 平台间切换角色与权限管理范围。

## 数据库

现有数据库必须执行：

```text
docs/database/iam/migrations/2026-12-03__rbac_foundation.sql
```

已核对当前开发库尚缺少迁移新增列时，启动 RBAC 查询会失败；部署前必须先完成迁移。

## 验证

- `mvn -pl md-iam -am test`：md-iam 21 个、安全 starter 5 个测试通过。
- `mvn -pl md-iam -am -DskipTests compile`：通过。
- `mvn dependency:tree` 确认 md-iam 使用 MyBatis-Plus 3.5.14，源码无 JdbcTemplate。
- `md-portal-homepage npm run typecheck`：通过。
- `md-portal-homepage npm test`：42 个测试通过。
- `md-portal-homepage npm run build`：生产构建通过。

## 后续

- Agent/Data 业务接口逐步增加 `@PreAuthorize` 权限码。
- Agent 资源级授权表与页面。
- 管理员审批工单和审批页面。

# 2026-12-03 IAM 启动与 IDEA JDK 修复

## 现象

- IntelliJ 报：`没有为模块 'md-security-webflux-spring-boot-starter' / 'md-common-core' 指定 JDK`。
- IAM 启动报：`preFilterAuthorizationMethodInterceptor` Bean 重复定义。
- 子模块直接执行 `mvn spring-boot:run` 时，内部 starter 无法从公网仓库解析。

## 修复

- 在本机 `.idea/misc.xml` 指定 Project SDK 为 `ms-21`，语言级别为 `JDK_21`。
- 将 `.idea/compiler.xml` 的默认字节码目标从 17 调整为 21。
- 删除 `IamApplication` 上 MVC 风格的 `@EnableMethodSecurity`。
- 方法安全统一由 `md-security-webflux-spring-boot-starter` 的 `@EnableReactiveMethodSecurity` 提供。
- 增加回归断言：IAM 启动类不得再次声明 `@EnableMethodSecurity`。
- 文档补充：子模块 `spring-boot:run` 前先执行
  `mvn -pl md-iam -am -DskipTests install`。

## 验证

- `mvn -pl md-iam -am -DskipTests install` 成功。
- `mvn -pl md-iam spring-boot:run` 成功启动 Netty，端口 19090 验证。
- `GET /auth/jwks` 返回 HTTP 200。
- MyBatis-Plus 3.5.14 初始化成功，Hikari 与 MySQL 连接成功。
- 已对开发库 `md_iam` 执行 RBAC 迁移，补齐 `iam_role`、`iam_permission`、
  `user_role`、`role_permission` 缺失列。
- 使用真实登录接口验证：登录成功，`/api/auth/me` 成功，`/user/users` 成功。
- 登录失败根因是数据库尚未迁移，签发 JWT 时查询
  `iam_permission.status` 报 `Unknown column`，不是密码错误。

> `.idea/` 在本仓库中被 Git 忽略；SDK 配置只修复当前开发机，团队成员仍需在 IDEA 中选择 JDK 21。

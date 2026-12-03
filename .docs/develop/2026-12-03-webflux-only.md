# 2026-12-03 后端 WebFlux 统一改造

## 需求

后端全部使用 Spring WebFlux，删除 MVC、Servlet 容器和 Servlet API；后续 agent、data、personnel 平台遵循同一技术栈。

## 本次修改

- 删除 `md-security-spring-boot-starter` 和 `md-common-web`。
- 根 POM 与公共模块移除上述模块的聚合项和 dependencyManagement。
- `md-iam`、`data-platform` 从 `spring-boot-starter-web` 切换到 `spring-boot-starter-webflux`。
- IAM 登录、用户、RBAC 控制器改为返回 `Mono` / `Flux`。
- IAM 的 JDBC 阻塞调用通过 `Mono.fromCallable(...).subscribeOn(Schedulers.boundedElastic())` 卸荷。
- Data Platform 的 Ping、Indicator、MetricSync 控制器改为响应式返回。
- Data Platform 异常处理从 MVC `@ControllerAdvice` 改为 WebFlux `@RestControllerAdvice`。
- Data Platform 的 `server.servlet.context-path` 改为 `spring.webflux.base-path`。
- Data Platform 契约测试从 MockMvc 改为 WebTestClient，并修正服务端响应编码器配置，确保 `LocalDateTime` 仍按 ISO 文本输出。
- IAM 和 Data Platform 增加 classpath 断言，确认不存在 `DispatcherServlet` / `spring-webmvc`。
- 根 POM 增加 Maven Enforcer，禁止重新引入：
  - `spring-boot-starter-web`
  - `spring-boot-starter-tomcat`
  - `spring-webmvc`
  - `tomcat-embed-core`
  - `jakarta.servlet-api`
  - `javax.servlet-api`

## 说明

- Spring Security 6.5 的 `spring-security-web` 构件同时包含 Servlet 与 Reactive 实现；WebFlux 安全配置仍需要该构件，不能用旧 MVC starter 的命名判断。
- `personnel-platform` 按 `md-personnel-model`、`md-personnel-server`、`md-personnel-bootstrap` 三层结构建设，后端使用 `spring-boot-starter-webflux` 和 WebFlux security starter。

## 验证

- `mvn validate`：19 个 Maven 模块的 MVC/Servlet 依赖禁令全部通过。
- `mvn -DskipTests package`：19 个 Maven 模块全量编译、测试编译和打包通过。
- WebFlux 迁移相关定向测试共 36 个通过：security starter 3 个、IAM 5 个、Agent Server 2 个、Agent Bootstrap 11 个、Data Server 15 个。
- Maven 依赖树未发现 `spring-webmvc`、`tomcat-embed-core`、`jakarta.servlet-api`。
- 全仓源码扫描无 `org.springframework.web.servlet`、`MockMvc`、`WebMvcConfigurer`、Servlet `SecurityFilterChain` / `HttpSecurity` 的实际使用。
- 全仓 `mvn test` 已执行到 Agent Server；当前 7 个失败与 WebFlux 迁移无关，原因是测试依赖缺失的 `workspace/agents` 本地数据和本地会话落盘断言。

## 后续约束

- 新接口直接返回 `Mono` / `Flux`，不得使用 `DeferredResult`、`SseEmitter` 或 Servlet request/response。
- 阻塞式 SDK 与 JDBC 调用必须切到 `boundedElastic`。
- 新增 Web 依赖先检查依赖树；Enforcer 在 `validate` 阶段会阻止 MVC/Servlet 依赖回归。

# md-admin-platform

内部自用平台主仓(maven mono-repo)。多套内部平台共用一套用户鉴权与一个网关,可整体部署(一对多),也可单平台独立部署(一对一,同一套二进制换部署配置)。

## 目录结构

```
md-admin-platform/
├── pom.xml                                    聚合根 com.md.admin:md-admin-platform
├── md-common-core/                            共享基础(统一 Result/异常/工具)
├── md-security-webflux-spring-boot-starter/   纯 WebFlux JWT resource-server(@CurrentUser/@PreAuthorize)
├── md-iam/                                    统一用户鉴权与 RBAC(runnable):MyBatis-Plus、账号、角色权限、RS256 JWT
├── md-gateway/                                统一网关(runnable):前缀路由 + JWT 校验 + 白名单
├── agent-platform/                            业务平台①后端
├── data-platform/                             业务平台②(骨架就绪:md-data-bootstrap/server/model)
├── personnel-platform/                        人事/管理平台③:用户、成员、角色、权限
└── docs/                                      项目文档唯一总入口
    ├── architecture/                          架构与长期技术模型
    ├── agent/                                 Agent 设计与历史资料
    ├── data/                                  Data 契约、字典与 ES
    ├── deployment/                            部署说明与历史清单
    ├── database/                              当前 DDL 与迁移说明
    ├── operations/                            运维、可观测与验收
    └── changelog/                             按日期记录的实现历史
```

## 文档入口

项目文档统一从 [docs/README.md](docs/README.md) 开始：

- [Agent 平台文档导航](docs/agent/README.md)
- [部署与可观测](docs/operations/README.md)
- [验收与测试](docs/operations/acceptance.md)
- [文档管理规范](docs/contributing/documentation.md)

所有长期维护的文档统一位于根级 `docs/`。各模块根目录只保留解释
构建、运行和模块边界的 `README.md`。

## 构建 / 运行

```bash
mvn -DskipTests install     # 首次构建，同时安装内部 starter 到本地 Maven 仓库
java -jar md-iam/target/md-iam-0.0.1-SNAPSHOT.jar        # 统一鉴权(默认 9090)
java -jar md-gateway/target/md-gateway-0.0.1-SNAPSHOT.jar # 统一网关(默认 8080)
```

单独在 `md-iam` 子目录执行 `mvn spring-boot:run` 前，必须先完成一次 `mvn -pl md-iam -am -DskipTests install`；
否则 Maven 会尝试从公网仓库解析内部模块 `md-security-webflux-spring-boot-starter` 并失败。
IntelliJ 直接运行 `IamApplication` 不需要这一步，但需要 Project SDK 为 JDK 21。

## 前端仓库

四个 SPA 统一维护在独立仓库目录：

```text
..\md-platform-frontends
```

包括门户、Agent、数据和 Personnel 前端。本后端仓库不再保存前端源码或 Node 构建配置。

Agent 平台后端可按模块构建：

```bash
mvn -pl agent-platform/md-agent-bootstrap -am -DskipTests package
```

## 端口与服务名

| 服务 | spring.application.name | 端口 | 备注 |
|---|---|---|---|
| md-gateway | md-gateway | 8080 | 唯一对外入口 |
| md-iam | md-iam | 9090 | 签发/校验 JWT |
| agent-platform | md-agent-platform | 9091 | |
| data-platform | data-platform | 9092 | context-path `/data-platform` |
| personnel-platform | personnel-platform | 9130 | context-path `/personnel-platform` |

端口、服务名、Nacos 坐标都只写在各自的 `src/main/resources/bootstrap.yml` 一处,
可以用 `SERVER_PORT` 覆盖;业务配置在 `application.yml`。

## 配置来源:四个服务统一走 Nacos

| 环境 | 配置从哪来 |
|---|---|
| local | jar 里的 `application.yml`。Nacos 全关,只认本地文件 |
| prod | Nacos 上的 `<服务名>.yaml`（`md-iam.yaml` / `md-gateway.yaml` / `data-platform.yaml` / `md-agent-platform.yaml`） |

dataId 就是 `spring.application.name`,四个服务一个写法,由 bootstrap.yml 的 prod 段驱动:
`spring.config.import: optional:nacos:${spring.application.name}.yaml`。

> 真实 `application.yml`、本地 `.env.local`、JWT 私钥和 K8s Secret 不进入 Git。
> 本地运行时请从 Nacos、环境变量或部署环境注入配置；示例值参考现有的
> `application.example.yml`、模块配置说明与 `deploy/demo/k8s/`。

## 环境选择(local / prod)

每个服务的 `bootstrap.yml` 里都是 `spring.profiles.active: ${SPRING_PROFILES_ACTIVE:local}`:

- **不设 `SPRING_PROFILES_ACTIVE`(即 local)**:不连 Nacos,全部读本地配置文件,
  `java -jar` 直接能起,不依赖任何中间件。
- **`SPRING_PROFILES_ACTIVE=prod`**:由 bootstrap.yml 里 `on-profile: prod` 那一段打开 Nacos,
  做两件事:注册自己 + 拉 `<服务名>.yaml` 覆盖本地 `application.yml`。
  k8s 清单里就是这么设的(见 `deploy/demo/k8s/`)。

⚠️ **k8s 清单里的 `env` 优先级高于 Nacos 上的配置**(已实测)。要把某个值交给 Nacos 管,
得先把清单里对应的那行 env 删掉;只改 Nacos 而 env 还在,是不会有任何反应的。

**一个 bootstrap.yml 写完所有环境**:多文档(YAML 的 `---`)+ `spring.config.activate.on-profile`
给每个环境一段,段内把该环境的 Nacos 坐标写全 —— 单看一段就知道它连哪台,不用把两段合起来推。
业务配置不按环境分叉 —— 分叉越多,"本地跑通了、线上不是这套"的风险越大。

## 角色约定

`SUPER_ADMIN`(跨平台)/ `ADMIN` / `VIEWER`。用户与“能进哪些平台、平台内角色”见 `user_platform`;
资源级授权落各业务平台自身(方法级 `@PreAuthorize`),md-iam 只做认证与平台成员判定。

完整的多角色、权限码、JWT claims、资源级授权和管理员审批设计见
[`docs/security/rbac.md`](docs/security/rbac.md)。

Personnel RBAC 页面位于独立前端仓库的 `personnel-web`，部署路径为 `/personnel/`，
复用门户登录态，不单独提供登录页。

> 企微/飞书 bot 收发长连接**不经过 md-gateway**,由业务平台直连/内网处理。

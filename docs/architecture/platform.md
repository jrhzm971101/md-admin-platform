# md-admin-platform 架构说明

## 目标

- 一套代码支持 **一对多**(一套 md-iam + md-gateway 服务多个业务平台)与 **一对一**(单平台自带 md-iam/gateway=隔离部署)。拓扑由部署配置(Nacos namespace + docker-compose 服务清单)决定,不改代码。
- 中心账号 + 平台成员角色;业务平台各自库、各自资源级授权。
- 后端统一使用 **Spring WebFlux**,不保留 Spring MVC、Tomcat Servlet 容器或 Servlet API 依赖。

## 运行时拓扑(同机 docker-compose 为例)

```
浏览器 ──> nginx(前端静态资源; /data/ /agent/ /personnel/ 是**页面**段)
        └─> md-gateway(后端唯一入口)
            ├──/api/auth/** /auth/** /user/** /iam/** ──> md-iam   登录/回调/jwks/me/用户与成员管理
            ├──/agent-platform/** ──> agent-platform
            ├──/data-platform/**  ──> data-platform
            └──/personnel-platform/** ──> personnel-platform
```

- 各服务独立 JVM/端口/`spring.application.name`;Nacos 只在 prod 环境启用(local 全本地配置,见下)。
- 网关按前缀路由,路由表是 **md-gateway 的配置**(`md.gateway.routes`),由 `GatewayRoutesConfig`
  翻译成 `RouteDefinition`;整段搬到 Nacos Config 也只是换个地方写同一份 YAML,不用改代码。
  - **别改回 Gateway 原生前缀** `spring.cloud.gateway.server.webflux.routes`:实测(Boot 3.5.2 + Gateway 4.3.0 + JDK 21)
    只要一条路由**同时**写了 `predicates` 和 `uri`,`uri` 就**静默丢失**,随后 `@NotNull` 校验失败、网关直接起不来
    (报 `routes[0].uri Value: "null"`);老前缀 `spring.cloud.gateway.routes` 一样绑不上。所以 `MdGatewayProperties.RouteSpec`
    必须是 record(构造器绑定),不能改回普通类。详见 `md-gateway/src/main/resources/application.yml` 里的注释。
- 每条路由的 `uri` 都是 `${MD_GATEWAY_XXX_URI:http://localhost:<本地端口>}`:
  local profile 直接连本机服务，prod 由 Nacos 配置、k8s Service DNS 或环境变量覆盖成
  `http://<Service 名>:<端口>` / `lb://...`。**路由清单只有一份** —— 部署环境只覆盖 uri,
  不会出现"新加的路由只写在代码里、集群里悄悄不存在"这种偏差。
- **页面段与接口段是两套前缀,不要混**:`/data/` 是数据平台的**页面**(md-data-hub 前端), `/data-platform/**`
  才是它的**接口**(服务 context-path)。混用的后果是"页面路径"被当成"要校验平台权限的接口"。
- 只有 gateway 对外;下游只监听内网,避免绕网关。
- 企微/飞书 bot 长连接不走 gateway。

## 鉴权模型

1. **md-iam** 中心化:账号(platform_user)、第三方身份(user_identity: feishu/wecom open_id|userid)、平台成员(user_platform)。
2. 登录(本地密码 + 扫码 SSO)统一签发 **RS256 JWT**,私钥只在 iam,公钥 `/auth/jwks`。
3. **不引入 OAuth2 授权服务器**(Spring Authorization Server):md-iam 只做自签 RS256 JWT 的签发方。登录方式(密码/企微/飞书)只决定"如何得到 platform_user",令牌形态与校验方式完全一致。
4. **md-gateway(认证 + 粗准入)**:所有前端 API 请求先经过网关。网关验 JWT → 按路径前缀解析平台编码 →
   校验 JWT 的 `platforms` claim(成员平台清单,SUPER_ADMIN 全局放行)→ 透传原 `Authorization`。
   成员来源在签发时写入,网关不逐请求回查 md-iam。业务服务仍校验 JWT，避免绕过网关直连时失去身份约束；
   具体资源的数据权限继续由各业务平台负责。
5. **业务平台(细授权)**:引 `md-security-webflux-spring-boot-starter`,再验 JWT + 响应式方法级 `@PreAuthorize`。角色取自 JWT 的
   `platform_roles` claim(如 `{"data":"ADMIN"}`),starter 只把**本平台那一项**映射成 `ROLE_<角色>`
   (本平台编码由 `md.security.platform-code` 指定),`/api/auth/me` 也原样返回 `platformRoles`。
   - 为什么不逐请求回查库:授权信息在签发时就写进票里,库只在对账/后台展示时读 —— 否则网关和每个平台都变成 iam 的同步依赖。
   - 为什么只认本平台那一项:三个平台的角色全塞进去,data-platform 的 `@PreAuthorize("hasRole('ADMIN')")` 会被
     agent-platform 上的 ADMIN 满足 ⇒ 越权。只认本平台,越权在框架层就不成立。

### 令牌生命周期(2026-09 加固)

- **两张票**:访问票(RS256 JWT,默认 30 分钟) + 刷新票(不透明随机串,默认 7 天,库里只存 SHA-256)。
- **刷新票一次一换**:`POST /api/auth/refresh` 每次同时返回新访问票和新刷新票,旧刷新票当场作废。
  60 秒宽限内的"旧票再来一次"按弱网重试处理,不作废整条链;超出宽限判为重放,**整条票链作废**。
- **访问票无状态 + 黑名单兜底**:JWT 签出去就改不了,所以登出/踢人/禁用会写入 `revoked_token`
  (只装提前作废的,行数≈访问票有效期内被作废的票数)。iam 自己逐请求查库;网关不逐请求回查,
  而是每 10 秒拉一次**全量快照**缓存在本地。
  - 为什么是快照、不是增量:时间游标一旦偏了(两边时钟不一致、DATETIME 只到秒、越序提交)就会**永久漏票**,
    而漏票的表现是"登出了票还能用" —— 不报错、没人发现。表被裁剪在 30 分钟窗口内,全量拉足够便宜,还自带自愈。
  - 代价:**生效延迟 ≤ 1 个轮询周期(默认 10 秒)**;直连 iam 时立即生效。
- **权限版本 pv**:`platform_user.permission_version` 写进 JWT 的 `pv` claim。把人移出平台 → 版本 +1 并记
  `permission_event` → 网关比对"票里的 pv < 当前 pv"即判失效。"移出平台"因此是秒级生效,不用等访问票自然过期。
  没带 pv 的老票一律放行(否则上线那一刻就是全员掉线),最多个把小时自然淘汰完。
- **前端**:401 → 用刷新票静默换一张、原样重放一次(只重放一次;并发 401 走单飞,只换一次票);
  刷新票也废了才清会话回登录页。门户进页面时若访问票剩余不足 5 分钟会先换票。
  实现见独立前端仓库中的 `md-portal-homepage/src/api/http.ts`。
- **CORS 默认关闭**:门户与各平台同域,走网关/代理。要开就显式列来源,不要用 `*`
  —— 带 Bearer 的接口不能对通配来源开放。
- **登录防爆破**:按账号失败计数锁定(默认 5 次锁 10 分钟) + 按 IP 每分钟限速(默认 20 次),命中返回 HTTP 429。

### 时间字段约定

`revoked_token.revoked_at`、`permission_event.changed_at` 这类时间列**一律由应用写入,不用 `DEFAULT CURRENT_TIMESTAMP`**。
库所在机器的时区与本服务不一定一致(实测远端 MySQL 是 UTC、应用是 +08:00),两边混用会让"按时间比大小"的查询
**静默查不到数据** —— 线上表现就是网关永远拉不到新作废的票、登出后旧票照样能用。

## 平台注册表(platform 表)

"门户跳去哪个平台"和"网关拿哪段前缀去校验平台权限"是**两件事**,所以是两列,别合成一列:

| 列 | 语义 | 例子 |
|---|---|---|
| `home_path` | 门户跳转的**页面**路径 | `/data/` |
| `api_prefix` | 网关校验平台权限的**接口**前缀 | `/data-platform/**` |

- 原先只有一列 `platform.route_prefix`,既想当页面路径又想当接口前缀:结果 `/data/` 两边都对不上,
  而且**代码里没有任何引用** —— 属于"配了但不生效"的静默错误,已拆成两列。
- 新库直接跑 `docs/database/iam/md_iam.sql`;老库跑 `docs/database/iam/migrations/2026-09-23__platform_home_path_api_prefix.sql`
  (`md_iam.sql` 不会给已存在的表补列)。

## 前端交付(nginx)

- 四个 SPA 源码统一维护在独立仓库 `md-platform-frontends`,不放在后端 Maven 仓库中。
- 门户、Agent、数据和 Personnel 由该仓库一次 Docker build 打进同一个 Nginx 镜像:
  `/` 是门户,`/agent/`、`/data/`、`/personnel/` 是三个业务前端。
- 代理正则**必须与 `md.gateway.routes` 的前缀清单逐字对齐**。漏一个前缀的后果不是报错,而是该请求落到
  `location /` 拿到**门户首页 HTTP 200** —— 前端看到"接口返回一段 HTML",表现像解析失败,极难排查
  (实测漏 `/user/` 就是这个现象)。
- `X-Forwarded-For` 用 **`$remote_addr` 覆盖**,不用 `$proxy_add_x_forwarded_for` 追加。原因:网关默认会把
  收到的 XFF **追加**进去(`x-forwarded.for-append` 默认 true),而 iam 的按 IP 限流取 `split(",")[0]`,
  也就是最左边那个 = **客户端自填的值** ⇒ 攻击者每请求换一个假 IP 就能绕过 20/min 限流
  (账号维度 5 次锁定不受影响)。覆盖成真实对端地址后,链路上只有 nginx 写的那一个值,不可伪造。
  - 反过来的做法(**不要**用):关掉网关的 for-append。那样 XFF 会变成 nginx Pod 的地址,全站共用一个限流桶。

### WebFlux 约束

- 所有 HTTP 接口返回 `Mono` / `Flux`,流式场景直接返回 SSE。
- JDBC、文件下载、OkHttp、Nacos 等阻塞调用必须切到 `Schedulers.boundedElastic()`,不能占用 event loop。
- 分页查询不要引入 Servlet 的 `PageReq` / `WebUtils`;公共响应模型只保留与传输技术无关的结构。
- 根 POM 的 Maven Enforcer 会阻止重新引入 `spring-boot-starter-web`、`spring-webmvc`、Tomcat Core 和 Servlet API。

## 部署(k8s)

清单在 `docs/deployment/legacy-k8s/`。约定:**只有 md-gateway 一个 NodePort**(30909,接手 agent-platform 原来那个),
iam / data-platform / agent-platform 全是 ClusterIP。

- 清单里的地址一律写 **Service 名**(`mysql:3306` / `nacos:8848`),不走 NodePort —— 走 NodePort 等于
  出集群再绕回来,多一跳,还多一个"节点 IP 变了就全崩"的耦合。前提是同一个 namespace。
- **连不连 Nacos 只有一个开关:`SPRING_PROFILES_ACTIVE`**。不设(= local)全部读 jar 内的本地配置,
  清单里去掉那一行就是降级手段;`prod` 由 bootstrap.yml 里 `on-profile: prod` 那一段打开 Nacos。
- **fail-fast 关掉是有意的**:默认 `fail-fast=true` 时 Nacos 不可达 = 应用启动失败退出(实测 exit 1) =
  Pod CrashLoopBackOff,Nacos 重启会带走一片服务。prod 段里写了 `fail-fast: false`,
  实测 Nacos 不可达时只报 ERROR、服务照常起。代价是注册表可能少一条 —— 本项目路由走 k8s Service DNS,
  没有消费方,所以这个代价可以接受。要严格些就删掉那一行。
- **prod 下 Nacos 配置会盖住本地 `application.yml`**。data / agent 是通过
  `spring.config.import: optional:nacos:<name>.yaml` 拉的,**dataId 必须带扩展名**:实测请求的 dataId
  就是 `nacos:` 后面那串原文,扩展名只用于决定解析方式、不会自动补。改了代码里的配置却不生效时,
  先去 Nacos 看有没有同名 dataId。`optional:` 只保证"拉不到不报错",不保证"拉到的不会覆盖本地"。
- 网关路由 uri 的 host 必须与各 Service 的 `name:port` 逐字一致,所以**改 Service 名等于改路由**。
- `MD_IAM_ISSUER` 在 iam / gateway / data-platform **三处必须一致**(不一致 = 所有票验不过 = 全站 401);
  `MD_IAM_INTERNAL_TOKEN` 在 iam / gateway **两处必须一致**(不一致 = 网关拉不到作废票快照 = 
  登出后旧票还能用,而且只在 WARN 日志里出现)。这两项都放在共用的 `md-platform-secret` 里,只定义一次。
- **iam 的 JWT 私钥必须落持久卷**(清单里是 hostPath + `MD_IAM_JWT_KEY_FILE`)。
  落在容器可写层的话,Pod 一重启就换密钥 = 已发出的票全部失效,表现是"用户莫名其妙全体掉线"。
- 探针分两种写法,不是随手写的:iam / gateway **没引 actuator**,`/actuator/health` 实测是 404,
  只能 `tcpSocket`(写成 `httpGet` 会被 k8s 当失败 → CrashLoopBackOff);data-platform 引了 actuator,
  用 `httpGet`,但路径**必须带 context-path**(`/data-platform/actuator/health` 才是 200)。

## 模块职责

| 模块 | 类型 | 职责 |
|---|---|---|
| md-common-core | lib | 统一 Result/ResultCode/BizException/工具 |
| md-security-webflux-spring-boot-starter | lib | WebFlux resource-server、JWT claims、@CurrentUser |
| md-iam | runnable | 账号/身份/平台成员 CRUD、登录/SSO、RS256 JWT、/auth/jwks、/api/auth/me |
| md-gateway | runnable | 前缀路由、JWT 校验、白名单、CORS/限流 |
| agent/data/personnel-platform | 业务 | 各自库;统一采用 bootstrap/server/model 三层结构 |

## 工程约定

- `groupId com.md.admin`,版本吃根 pom BOM;构件命名尽量 `<平台>-<服务>`。
- 配置分两层:`bootstrap.yml` 放定位类(服务名/端口/Nacos 坐标/环境选择),`application.yml` 放业务配置。
  `bootstrap.yml` **一个文件写完所有环境**:多文档(YAML 的 `---`)+ `spring.config.activate.on-profile`,
  每个环境一段(与 lms-backend 的 bootstrap.yaml 同一写法),不另开 `bootstrap-{profile}.yml` ——
  环境一多就会散成几个文件,改了 prod 那份、忘了另一份。每个环境**自成一段、段内写全坐标**,
  单看一段就知道这个环境连哪台 Nacos(不写成"基线段 + 各环境只写差异项":那样得把两段合起来推)。
  环境由 `SPRING_PROFILES_ACTIVE` 选:不设(=local)全部读本地文件、不连 Nacos;`prod` 打开 Nacos
  (每环境 namespace,每应用 dataId)。密钥/JWT key 入 env/Nacos。
- 库:md_iam 一中心库;每个业务平台各自库,跨服务不共享表,Feign 内网调用。
- md-iam 数据访问统一使用 MyBatis-Plus；RBAC 联表查询集中在 Mapper，业务服务不直接使用 `JdbcTemplate`。
- 每个业务平台建 `ARCHITECTURE.md` 记录:拆了哪些服务、路由前缀、归属库。

## 端口/服务名

| 服务 | spring.application.name | 端口 | 说明 |
|---|---|---|---|
| md-gateway | md-gateway | 8080 | 唯一对外入口 |
| md-iam | md-iam | 9090 | 签发/校验 JWT |
| agent-platform | md-agent-platform | 9091 | 现 Md-Agent-Platform,原 9090 |
| data-platform | data-platform | 9092 | context-path `/data-platform` |
| personnel-platform | personnel-platform | 9130 | context-path `/personnel-platform` |

端口都写成 `${SERVER_PORT:默认值}`,只出现在各自的 bootstrap.yml 里,清单里用同名环境变量覆盖。

## 落地顺序

1. 本骨架:md-common-core → security starter → md-iam → md-gateway(可整仓编译)
2. 并入 agent-platform(现 Md-Agent-Platform 根 pom 加 `<parent>`,内部不动)
3. 数据/人事平台按同模板建(data/personnel 均已建立 bootstrap/server/model 骨架)
4. 接企微/飞书扫码登录。
5. 补交付物:docker-compose / k8s 清单、Dockerfile(iam 与 gateway 目前都没有)、探针(两侧都还没引 actuator)。
6. 路由表已经从代码挪进配置(`md.gateway.routes`),真正搬去 Nacos Config 时只需把这段 YAML 换地方
   (顺便留意上面那条 binder 缺陷,搬完要起一次网关验证 4 条路由都还在)。

## 待定与已知问题

- **站点(Uganda/Ghana)算不算权限维度**:目前票里没有站点维度,平台内角色也不按站点细分。若要"同一平台内
  A 站点的人看不到 B 站点数据",得补一套(站点 × 角色)授权模型 —— **尚未决定**。
- **md_iam 里的 RBAC 四张表是空壳**:`iam_role` / `iam_permission` / `user_role` / `role_permission`
  代码里没有任何引用、数据也全是 0 行。当前授权只用到 `platform_user.role` + `user_platform.role`。
  要么真接进 RBAC,要么从库里清掉 —— 别留着造成"已经有权限系统"的假象。
- **md-common-web 与 MVC security starter 已删除**。后端统一 WebFlux;如需要公共异常处理,应提供响应式实现,
  不能把 Servlet 版本重新引回 classpath。
- **三个新服务都还没有 Dockerfile**(k8s 清单已有,见 `docs/deployment/legacy-k8s/`);iam / gateway 也没引 actuator,
  所以探针只能探 TCP 端口。要加 actuator 就把两个服务一起加,否则探针写法会不一致。
- **`/iam/**` 与 `/user/**` 是历史前缀**:`/iam/**` 现在没有对应接口(死路由),`/user/**` 指向 iam 的用户接口。
  收进 `/api/**` 需要同时改网关路由 + nginx 正则 + 前端,单独排一次,别顺手改。

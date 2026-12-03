# data-platform（业务平台②）

数据平台。服务名 `data-platform`，网关前缀 `/data/**`，端口 **9092**，归属库 **md-data-platform**。

工程骨架对齐 `agent-platform`：`bootstrap → server → model` 三模块单向依赖，先在单服务内分层，
出现独立部署/伸缩边界后再往 `md-data-server` 之上加子模块。

## 目录结构

```
data-platform/
├── pom.xml                     聚合根 com.md.dataplatform:md-data-platform
├── ARCHITECTURE.md             本平台的架构与约定（拆了哪些服务、路由前缀、归属库）
├── docs/db/                    库表 DDL：md_data.sql（本地）、doris_metric_fact.sql（跨团队契约）
│                               indicator_dict.md：指标字典库的表结构/接口契约/待办
├── docs/contract/              跨团队数据契约说明（指标取值）
├── docs/es/                    ES 索引模板与使用说明（报表派生层）
├── md-data-model/              模型层：DTO/POJO/VO，无 Spring 依赖
│   └── src/main/java/com/md/dataplatform/model/{base,req,rsp}
├── md-data-server/             服务层：controller / service / service.impl / config / util
│   └── src/main/java/com/md/dataplatform/server/**
└── md-data-bootstrap/          入口模块：主启动类 + 运行配置，唯一可执行 jar
    ├── src/main/java/com/md/dataplatform/DataPlatformApplication.java
    └── src/main/resources/{bootstrap.yml,application.yml}
```

依赖方向 `md-data-bootstrap → md-data-server → md-data-model`，不可倒置：
控制器/领域服务/基础设施都在 `md-data-server`，`md-data-bootstrap` 只负责启动与运行配置。

配置分两处：`bootstrap.yml` 放定位类配置（服务名/端口/Nacos 坐标，先加载），
`application.yml` 放业务配置（数据源/鉴权/平台参数）。bootstrap 上下文由
`spring-cloud-starter-bootstrap` 提供，缺它 `bootstrap.yml` 会被静默忽略。

## 构建 / 运行

```bash
mvn -DskipTests install                        # 在 data-platform/ 下构建
java -jar md-data-bootstrap/target/md-data-bootstrap-0.0.1-SNAPSHOT.jar
curl http://localhost:9092/data/ping           # {"code":0,"msg":"成功","data":{...}}
```

本地默认不连 Nacos（`spring.cloud.nacos.discovery/config.enabled=false`），也不要求 MySQL 可连，
起来即可探活；接入多服务后用环境变量开启 Nacos 注册与动态配置。

## 本地联调（前端 md-data-hub）

前端 dev server 在 5275，把 `/api/**` 代理到本服务的 9092（配置在 `md-data-hub/vite.config.ts`），
双方都不用改代码。联调要三样东西都在：

| 组件 | 位置 | 说明 |
|---|---|---|
| 库 | **共享开发 MySQL** `106.53.145.158:30306` | 与 agent-platform 同一台、同一套账号；库名 `md-data-platform` |
| 服务 | 本地 9092 | 见下方启动命令 |
| 前端 | md-data-hub，`npm run dev` | `.env.local` 里 `VITE_USE_MOCK=false` 才是联调态 |

**不要用本地库。** 连接目标与 agent-platform 对齐就够了 —— 本地再起一个 MariaDB 只会让两边
数据对不上，而联调的意义恰恰是打同一份数据。库名不同才是对的：跨服务不共享表，
各平台各自一个库（`md-agent-platform` / `md-data-platform`）。

连接参数默认值都写在 `application.yml`，可用 `MYSQL_HOST` / `MYSQL_PORT` / `MD_DATA_DB` /
`MYSQL_USERNAME` / `MYSQL_PASSWORD` 覆盖。

灌表结构（建库后执行一次即可；脚本可重复执行，且不会覆盖库里已改过的行）：

```bash
mysql -h 106.53.145.158 -P 30306 -u root -p md-data-platform < docs/db/md_data.sql
```

一个本机踩过的坑：那台 MySQL 8 的账号是 `caching_sha2_password`，**MariaDB 自带的客户端连不上**
（报 `Plugin caching_sha2_password could not be loaded`）。用 MySQL 官方客户端，或直接用
Connector/J（`mysql-connector-j-8.0.33.jar`，`allowMultiQueries=true` 可一次执行整个 DDL 文件）。

起服务。**默认不需要 token**：`md.security.enabled` 默认是 `false`（骨架阶段整体关鉴权，
启动会打一条 WARN），前端也不送 Authorization：

```bash
java -jar md-data-bootstrap/target/md-data-bootstrap-0.0.1-SNAPSHOT.jar \
  --server.port=9092
```

要回归真实形态就把鉴权打开：加 `--md.security.enabled=true`，此时接口要 Bearer JWT；
若只是想联调前端、又不方便拿 token，再加
`--spring.config.additional-location=file:./local-permit.yml` 放行读接口（该文件不进仓库）。

自检四步，都能过再去看页面：

```bash
curl "http://localhost:9092/data/ping"
curl -H "X-Project: MTN-Uganda" "http://localhost:9092/api/indicators?project=MTN-Uganda"  # 期望 49 条
curl -H "X-Project: MTN-Ghana"  "http://localhost:9092/api/indicators?project=MTN-Ghana"   # 期望 8 条
curl -H "X-Project: MTN-Uganda" "http://localhost:5275/api/indicators?project=MTN-Uganda"  # 经前端代理，同上
```

三个会把人绕进去的坑：

- **401** = 鉴权是开着的（有人设了 `MD_SECURITY_ENABLED=true` 或被 Nacos 覆盖），而请求没带合法 token。
  要么带 token，要么用 `local-permit.yml` 放行。注意后者里的 `permit-all` 是**整体替换**而不是追加，
  必须把 `/data/ping`、`/actuator/health`、`/error` 这几条原白名单一起抄上。
  另一个反直觉点：**哪怕路径在白名单里，只要请求带了过期/伪造的 token，照样 401**（实测）。
  所以关鉴权时前端也要把 Authorization 去掉，见下方「鉴权开关」。
- **列表有数据但 `baseValue` 全是 null** = 正常。当前值来自 `metric_fact`，而它由同步任务①
  从区域 Doris 拉取；联调阶段还没同步，页面显示「—」而不是 0（这是刻意的：0 会被当成真实取值）。
- **改完 `vite.config.ts` / `.env.local` 页面没变化** = dev server 没重启。这两个文件不热更新；
  改完记得重启 `npm run dev`。

## 依赖与约定

- 公共能力引 `md-common-core`（统一 `R`/`ResultCode`/`BizException`）+
  `md-security-webflux-spring-boot-starter`
  （resource-server 自动配置，验 md-iam JWT、`@CurrentUser`）；版本由根 pom 的 `dependencyManagement` 统一给。
- 自建库 `md-data-platform`，跨服务不共享表；持久化用 **MyBatis-Plus 3.5.14**（实体注解在 `md-data-model`，
  starter 在 `md-data-server`）。手写 SQL 集中在 `server/mapper`，`server/repository` 是数据访问门面。
  字段策略与 mapper 约定见 `ARCHITECTURE.md` 的「持久化」一节。
- 跨服务调用走 Feign 内网，对外只经 md-gateway。
- 网关 `lb://data-platform` 不剥离前缀，故本平台接口自带 `/data` 前缀（如 `GET /data/ping`）。

## 指标取值链路（本平台的核心业务）

```
各区域 Doris ──①Magic API 增量拉取──▶ 本地 MySQL 权威层 ──②本地复制──▶ 本地 ES 派生层
 (契约层)                              (告警唯一读取源)               (报表/探索/AI 归因)
```

- **告警只读 MySQL**；ES 是可丢弃的派生层，随时能从 MySQL 重灌。
- 同步层只做「照抄 + 时区换算 + 字典冗余展开」，不做业务转换。
- 详细设计见 `ARCHITECTURE.md` 的「指标取值三层架构」，字段级对照见
  `docs/db/metric_fact_field_mapping.md`。

代码在 `md-data-server` 的 `client` / `repository` / `service.impl` / `job` 包，运维端点：

```
POST /data/metric-sync/{projectCode}/{grain}/run              手工触发一次增量同步
POST /data/metric-sync/{projectCode}/{grain}/{statDate}/rebuild  按天重建（整天快照覆盖）
GET  /data/metric-sync/cursors                                两条链路的游标与健康状态
GET  /data/metric-sync/coverage?projectCode=&grain=&from=&to=  到齐闸门结论
```

这些端点**会写库，不对外开放**（不在 `permit-all` 里，必须带合法 JWT）。
默认全部关闭：`MD_METRIC_SYNC_ENABLED=true` 打开同步，
再按区域设 `MD_METRIC_SYNC_UGANDA_ENABLED` / `MD_METRIC_SYNC_GHANA_ENABLED` 与对应的 Magic 地址。

## 指标字典库（页面对照功能）

「全平台指标的唯一口径来源」，对应前端 md-data-hub 的 `IndicatorsPage.vue` + `IndicatorDetailDrawer.vue`。

```
GET    /api/indicators?project=X      列表（裸 JSON 数组）
GET    /api/indicators/{id}           详情：口径 SQL / 血缘 / 近 7 天走势 / 最近自检
POST   /api/indicators                新增（落库即 DRAFT + PAUSED）
PUT    /api/indicators/{id}           编辑
DELETE /api/indicators/{id}           删除
POST   /api/indicators/{id}/check     立即自检
```

同一套接口也挂在 `/data/indicators`（直连服务与运维脚本用）。
返回值**不加 `R` 包装**（前端 `apiJson<T>` 直接反序列化），错误走
`DataPlatformExceptionHandler`，用真实状态码 + `message` 字段。

代码位置：`controller/IndicatorController`、`service/impl/IndicatorServiceImpl`、
`repository/IndicatorRepository`、`util/MetricDailyAggregator`、`util/IndicatorRules`。
契约由 `IndicatorControllerContractTest` 锁住（字段名/状态码/时间格式）。

四件事必须知道：

- **字典不存当前值**。`baseValue` 每次从 `metric_fact` 取最新未下钻行；没数据返回 `null`，不写 0。
- **新增表单只填 10 个字段**，其余（`metric_code`/`value_type`/`agg_type`/`scale`/`freq_text`）由平台推导，
  推导规则集中在 `IndicatorRules`；`sql_text` 与分子分母口径属大数据团队，平台只读不写。
- **被启用规则引用的指标删不掉**，也不允许改会改变取值语义的字段（见 `docs/db/indicator_dict.md` 第三节）。
- **编辑口径 SQL 路径只能换目录，不能换脚本名**：脚本名就是 `metric_code`（与大数据团队的契约键）。

鉴权开关：`md.security.enabled`（默认 `false` = 全部放行，启动打 WARN；生产必须置 `true`）。
开关与前端 `.env.local` 的 `VITE_AUTH_DISABLED` 是一对，**要一起开一起关**：
开着鉴权而前端照发过期 token、或关着鉴权而前端照发 token，都会得到 401。

打开鉴权后，这几个接口要求 JWT。只联调前端时用 `md.security.permit-all` 放行需要的路径
（写一个不进仓库的 yml，用 `spring.config.additional-location` 叠加即可）：

```yaml
# local-permit.yml（本地文件，别提交）
md:
  security:
    permit-all:
      - /data/ping
      - /actuator/health
      - /error
      - /api/indicators
      - /api/indicators/**
```

```bash
java -jar md-data-bootstrap/target/md-data-bootstrap-0.0.1-SNAPSHOT.jar \
  --spring.config.additional-location=file:./local-permit.yml
```

历史上 `MD_SECURITY_ENABLED=false` 曾经等于"`MdSecurityAutoConfiguration` 整条不注册"，
请求落到 Spring Security 默认链 → **所有接口 401**（实测过，比不关还难查）。
现在 false 的语义已修正为"注册一条全放行的链，且不装 bearer filter"，
见 `MdSecurityAutoConfiguration#permitAllFilterChain`。

也不要把写接口加进提交进仓库的 `permit-all`。

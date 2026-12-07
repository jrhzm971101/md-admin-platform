# data-platform 架构说明

## 服务边界

| 项 | 值 |
|---|---|
| spring.application.name | `data-platform` |
| 网关路由前缀 | `/data/**` → `lb://data-platform`（不剥离前缀） |
| 端口 | 9092 |
| 归属库 | `md-data-platform`（本平台独占，跨服务不共享表） |
| 鉴权 | 网关粗准入（JWT `platforms` claim）+ 本平台 `@PreAuthorize` 细粒度 |

当前**单服务**：`md-data-bootstrap` / `md-data-server` / `md-data-model`。
拆微服务的触发条件：出现独立部署或独立伸缩边界（如采集侧与查询侧资源画像不同），
届时在 `data-platform/pom.xml` 的 `<modules>` 加项，把对应能力从 `md-data-server` 拆出。

## 模块职责

| 模块 | 类型 | 职责 |
|---|---|---|
| md-data-model | lib | DTO/POJO/VO；只依赖 jackson-annotations，不引 Spring |
| md-data-server | lib | controller / service / service.impl / config / util，全部业务与基础设施 |
| md-data-bootstrap | runnable | 主启动类 + `bootstrap.yml`/`application.yml`，唯一 repackage 成可执行 jar 的模块 |

包结构（`com.md.dataplatform`）：

```
model/base      持久化实体公共字段（BaseEntity）
model/req       请求 DTO（分页基类 PageQuery）
model/rsp       响应 VO
server/config   @ConfigurationProperties 与装配入口
server/controller  HTTP 接口，路径自带 /data 前缀
server/mapper    MyBatis-Plus Mapper：手写 SQL 只允许出现在这里
server/repository  数据访问门面：注入 mapper，对外 API 稳定；上层不直接碰 mapper
server/service  领域服务接口          server/service/impl  实现
server/util     平台内工具（按需新增）
```

## 配置

- 分两层：`bootstrap.yml` = 服务名/端口/Nacos 坐标（bootstrap 上下文先加载），
  `application.yml` = 数据源/鉴权/平台参数。bootstrap 上下文依赖 `spring-cloud-starter-bootstrap`（在 md-data-server 声明）。
- 每环境一个 Nacos namespace、本应用一个 dataId（`data-platform.yaml`），由 bootstrap 上下文加载；
  连不连 Nacos 由 `SPRING_PROFILES_ACTIVE` 决定：不设（= local）全走本地 `application.yml`，
  `prod` 由同一个 bootstrap.yml 里 `on-profile: prod` 那一段打开（含
  `spring.config.import: optional:nacos:data-platform.yaml`）。
- 敏感项（库密码、JWT/密钥）一律走环境变量或 Nacos，不落库、不入 git。
- `md.security.enabled=false` 时本平台全部放行，仅限本地调试/测试。

## 库表约定

- DDL 放 `docs/data/db/`，与 `md-iam` 的 `docs/database/iam/md_iam.sql` 分开维护：
  - `docs/data/db/md_data.sql` — 本平台 MySQL `md-data-platform`。含①平台侧元数据（指标字典/维度/状态枚举）
    和②**指标取值权威表** `metric_fact` + 同步游标 `metric_sync_cursor` + 到齐状态 `metric_day_coverage`。
  - `docs/data/db/doris_metric_fact.sql` — 各区域 Doris `ads`，存**指标取值与到齐状态**，
    大数据团队写、本平台只读。这是跨团队契约，字段/维度变更要双方确认后再改。
- 跨库只用 `metric_code` 字符串对齐，**不跨库 JOIN**（MySQL 与 Doris 无法 JOIN）。
- 实体继承 `model/base/BaseEntity`（`id` / `created_at` / `updated_at`），字段名与 DDL 一致。
- 分页查询 DTO 继承 `model/req/PageQuery`，用 `normalizedPageNum()` / `normalizedPageSize()` 归一化入参。

### 持久化：MyBatis-Plus 3.5.14

- 依赖分层：`md-data-model` 只引 `mybatis-plus-annotation`（`@TableName`/`@TableId`/`@TableField`），
  **不引** starter/core，保持「模型层不依赖运行期框架」；starter 在 `md-data-server`。
- 实体就近声明表名与主键（`@TableName` / `@TableId(type = IdType.AUTO)`），
  列名映射由 `application.yml` 的 `mybatis-plus.configuration.map-underscore-to-camel-case=true` 负责；
  对不上自动映射的列（`target_code→target`、`is_ready→ready`）在 mapper 里逐列写死，不靠约定。
- **哪些列不许被 UPDATE 写，写在实体的字段策略上，不是靠调用方少传字段**：

  | 列 | 策略 | 理由 |
  |---|---|---|
  | `created_at` | `updateStrategy = NEVER` | 创建时间不该被改 |
  | `updated_at` | `updateStrategy = NEVER` | **关键**：显式写 `updated_at` 会跳过 MySQL 的 `ON UPDATE CURRENT_TIMESTAMP`，链路②按 `updated_at` 游标复制 ES 就会停在原地 |
  | `sql_text` / `metric_code` / `project_code` | `updateStrategy = NEVER` | 属大数据团队或契约键，平台只读 |
  | `domain_code` | insert/update 均 `NEVER` | 平台只读、同步链路要读（展开进事实表），但页面保存不能覆盖 |
  | `metric_desc` / `unit` | `updateStrategy = ALWAYS` | 允许清空，否则用户删掉描述后保存无效 |

- Mapper 约定：**单列自增主键 + 常规 CRUD** 的表继承 `BaseMapper`
  （`metric_def`、`metric_tag`、`metric_lineage`、`metric_check_log`）；
  复合主键 / upsert / 聚合投影一律**不继承** `BaseMapper`，改为显式 SQL + 逐列
  `@Results` / `@ConstructorArgs`（不依赖下划线转驼峰与构造参数自动装配，开关一改错的是字段顺序而不是报错）。
- 写事务边界收在 `service/impl/*WriteService`：**先校验（纯内存）→ 再开事务 → 只做写**，
  避免参数非法时先撞连接池（400 变 500）。

## 指标取值三层架构（Doris → MySQL → ES）

```
各区域 Doris ads.metric_fact          契约层 —— 唯一口径来源，大数据团队写，本平台只读
      │  ① Magic API 增量拉取（跨区域唯一通道，按 etl_time 游标）
      ▼
本地 MySQL md-data-platform.metric_fact        权威层 —— 【告警唯一读取源】source of truth
      │  ② 本地单向复制（按 updated_at 游标）
      ▼
本地 ES metric_fact-{yyyyMMdd}        派生层 —— 报表 / 探索 / AI 归因；可随时从 MySQL 重建
```

三条边界（破坏任意一条都会让整套设计失去意义）：

1. **告警不读 ES。** 否则 ES 从"可丢弃的派生层"变成关键路径，故障隔离与可重建的收益全部作废。
2. **派生值只在 MySQL 生成、单向复制到 ES，绝不回写 Doris。** 回写等于造出第二套口径。
3. **同步层不做业务转换**，只做「照抄 + 时区换算 + 字典冗余展开」。

文档索引：

| 文档 | 内容 |
|---|---|
| `docs/data/db/metric_fact_field_mapping.md` | 三层字段逐一对照、刻意不做的字段、时区约定、变更流程 |
| `docs/data/db/md_data.sql` | MySQL 权威表 + 游标表 + 到齐状态表 DDL |
| `docs/data/db/doris_metric_fact.sql` | 跨团队契约表 DDL（大数据团队执行） |
| `docs/data/contract/metric_fact_contract.md` | 给大数据团队的契约说明：增量同步前提、待确认项、验收清单 |
| `docs/data/es/metric_fact_index_template.json`、`docs/data/es/README.md` | ES 模板（部署/写入约定/查询模板/风险） |

同步链路的代码位置（都在 `md-data-server`）：

| 包 / 类 | 职责 |
|---|---|
| `server/client/RegionMagicClient` | 区域 Magic API 客户端（带超时、结构化返回、截断可探测） |
| `server/client/MagicResponseParser` | 返回体解析；**找不到数据数组即抛异常**，不把"结构变了"当成"没数据" |
| `server/client/MetricFactRowMapper` | Doris 行 → 事实行（不猜粒度、不补零、串站点直接拒绝） |
| `server/service/impl/MetricFactSyncServiceImpl` | 链路①：增量拉取（触达 LIMIT 自动按天拆分）、字典展开、失败不推进水位 |
| `server/service/impl/MetricCoverageServiceImpl` | 到齐闸门：上游自报状态 × 本地实际行数 |
| `server/service/impl/MetricEsReplicationServiceImpl` | 链路②：按 `updated_at` 增量复制到日索引 |
| `server/job/MetricSyncJob` | 单心跳调度（按粒度分层频率）+ 新鲜度巡检 |
| `server/controller/MetricSyncController` | 运维端点：手工触发同步 / 按天重建 / 查看游标与闸门 |

前置条件：

- **MySQL ≥ 8.0.19**。仓储层的 upsert 用的是官方推荐的行别名写法
  `INSERT ... VALUES (...) AS new ON DUPLICATE KEY UPDATE col = new.col`
  （替代已废弃的 `VALUES(col)`）。若目标环境是 MariaDB 或更早的 MySQL，需要改回 `VALUES()` 写法。
  **实测（不要靠猜）**：MariaDB 11.4.4 执行该写法直接
  `ERROR 1064 (42000) ... near 'AS new'` —— MariaDB **不支持**这个语法。
  涉及 3 处 upsert：`MetricSyncCursorMapper.upsert`、`MetricDayCoverageMapper.upsert`、
  `MetricFactMapper.upsertBatch`。选型时若考虑 MariaDB，必须先把这 3 处改回 `VALUES(col)`。
- 默认 `data-platform.metric-sync.enabled=false`，且每个区域 `enabled=false` ——
  没配 Magic 地址时应用照常启动，只是不拉数。生产通过环境变量或 Nacos 打开。

## 数据层验证

单测（`mvn -U clean install`：md-data-server 111 条 + md-data-model 18 条）全部用 mock，**证明不了列映射** ——
SQL 里的列名写错、`@Results` 少一列、枚举存错值，mock 一律照过。所以数据层必须有一层打真库的测试。

| 手段 | 命令 / 位置 | 作用 |
|---|---|---|
| mock 单测 | `mvn -U clean install` | 业务规则、契约、SQL 拼装 |
| **真库验收** | `md-data-server/src/test/java/.../repository/RepositoryIT.java` | 列清单、参数绑定、`@Results`/`@ConstructorArgs` 映射、枚举映射、字段策略 |

`RepositoryIT` 的用法：

- 名字以 `IT` 结尾且带 `@EnabledIfEnvironmentVariable(named = "MD_DATA_IT", matches = "true")`，
  **surefire 默认不跑**，不会拖慢日常构建。
- 自带最小 Spring 上下文（`@SpringBootConfiguration` + `@EnableAutoConfiguration` + `@MapperScan`）。
  连接串由 `@DynamicPropertySource` 从 `MYSQL_*` / `MD_DATA_DB` 环境变量取，默认值与
  `application.yml` 一致（共享开发 MySQL `106.53.145.158:30306` / `md-data-platform`）——
  刻意不在测试里再抄一份 URL，否则会出现「改了配置忘了改测试」，验收跑在另一个库上，绿了也没意义。
  前提是该库已灌过 `docs/data/db/md_data.sql`。

```powershell
cd data-platform
$env:MD_DATA_IT='true'
mvn -U -o clean test '-Dtest=RepositoryIT' '-Dsurefire.failIfNoSpecifiedTests=false'
```

必须 `clean`：Windows 下句柄会让增量构建不刷新 class，拿到的是上一次编译的 SQL（曾因此误判「全绿」）。

当前目标库是 **MySQL 8.0.20**（共享开发库，与 agent-platform 同一台），`AS new` 可用，验收应当全绿。

已知结论（2026-09 实测，MariaDB 11.4.4；本地起库时会用到，留作对照）：

- 把 3 处 upsert 临时降级为 `ON DUPLICATE KEY UPDATE col = VALUES(col)` → **10/10 全绿**，
  说明列清单、参数绑定与列映射本身无误。
- 换回 `AS new` 方言重跑 → **10 个用例 7 过 3 错**，3 个错**全部**是 `AS new` 语法错误，
  即上文的 MariaDB 方言限制，不是代码 bug。在 MySQL 8.0.19+ 上不存在这 3 个错误。

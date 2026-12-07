# 指标字典库：表结构 / 接口契约 / 已定与未定

对应页面：md-data-hub 的「指标字典库」（`src/pages/IndicatorsPage.vue` + `src/components/IndicatorDetailDrawer.vue`）。
DDL：`docs/data/db/md_data.sql`。本文回答三件事：**数据存哪、接口长什么样、哪些字段是平台推的**。

---

## 一、表清单与职责

| 表 | 职责 | 谁写 |
|---|---|---|
| `metric_def` | 指标字典主表（口径、粒度、单位、状态、可见性） | 本平台（页面 CRUD）+ 种子脚本 |
| `metric_tag` | 指标标签（多值，从主表拆出来便于按标签检索） | 本平台（随指标增删） |
| `metric_lineage` | 血缘节点（上游来源 / 下游消费） | 上游=宽表那行由平台维护；其余由数据团队登记 |
| `metric_check_log` | 每次自检一行 | 本平台（点「立即自检」时写） |
| `alert_rule` / `alert_rule_condition` | **最小占位**：只承载「哪些启用规则引用了哪个指标」 | 告警规则模块（尚未落地） |
| `metric_fact`（已存在） | 指标的取值（权威层） | 同步任务①（Doris → MySQL） |

### 持久化：MyBatis-Plus 与 Mapper 清单

数据层用 **MyBatis-Plus 3.5.14**。实体注解（`@TableName`/`@TableId`/`@TableField`）放在 `md-data-model`，
starter 与 mapper 在 `md-data-server`。分工一句话：**手写 SQL 只出现在 `server/mapper`，
`server/repository` 注入 mapper 后对外提供稳定 API，上层（service / job）不直接碰 mapper。**

| Mapper | 表 | 形态 | 说明 |
|---|---|---|---|
| `MetricDefMapper` | `metric_def` | 继承 `BaseMapper` | 单列自增主键，常规 CRUD 全由 MyBatis-Plus 生成；另加 `selectDict`（同步链路窄投影，只取 7 列） |
| `MetricTagMapper` | `metric_tag` | 继承 `BaseMapper` | 复合主键，只用条件查询/按条件删；批量写走一条多值 INSERT |
| `MetricLineageMapper` | `metric_lineage` | 继承 `BaseMapper` | 条件查询与按条件删 |
| `MetricCheckLogMapper` | `metric_check_log` | 继承 `BaseMapper` | 插入 + 按主键倒序取一条 |
| `AlertRuleRefMapper` | `alert_rule_condition ⋈ alert_rule` | 显式 SQL | 指标 → 启用规则 id；规则表替换时只改这一个文件 |
| `MetricFactMapper` | `metric_fact` | **不继承** | 聚合投影 + 批量 upsert，逐列 `@Results`/`@ConstructorArgs` |
| `MetricSyncCursorMapper` | `metric_sync_cursor` | **不继承** | 复合主键 + upsert |
| `MetricDayCoverageMapper` | `metric_day_coverage` | **不继承** | 复合主键 + upsert |

「哪些列不许被 UPDATE 写」写在实体的字段策略上（`updateStrategy = NEVER`），不是靠调用方少传字段：
`created_at`、`updated_at`、`metric_code`、`project_code`、`sql_text`，以及 `domain_code`（insert/update 全 `NEVER`）。
其中 `updated_at` 尤其关键 —— 显式写它会让链路②的 ES 增量复制游标停摆。

关键取舍：**字典里不存「当前值」**。`baseValue` 每次从 `metric_fact` 取最新未下钻行（`dim_channel='ALL' AND dim_customer_segment='ALL'`）。
理由：口径与取值是两件事 —— 取值每小时变，口径不该跟着变；把当前值塞进字典会让「改口径」和「刷新数据」变成同一种写操作。

### 字段来源：哪些是平台推的

页面新增表单只收集 10 个字段，其余由平台推导。**推导集中在一处**（`IndicatorRules` / `MetricAggType.derive`），可单测：

| 落库列 | 来源 | 说明 |
|---|---|---|
| `metric_code` | 从 `sql` 路径的文件名推导 | `etl/ug/reg_success_rate.sql -> reg_success_rate`。**推不出就报 400，不生成占位编码** —— 猜出来的编码在远端 Doris 没有对应数据，页面会显示成「暂无数据」，最难查。编辑时维持不变式 `metric_code == derive(src_sql_path)`：允许换目录，换脚本名报 400（理由见「三道保护」第 2 条）。 |
| `indicator_kind` | 页面「类型」直传 | NUMERIC / STATE / STATISTICAL |
| `value_type` | 由 `indicator_kind` 推导 | STATE → STATE，其余 → NUMBER。取值列只能二选一，不允许两处独立填。 |
| `agg_type` | 由「分类 + 单位」推导 | 状态型 → LAST；单位 `%`/`‰` → RATIO；其余 → SUM。**这是默认值不是定论**：快照型（余额不该求和）与流量型光看分类分不出来，发布前必须由大数据团队复核（见 `md_data.sql` 头部 [2]）。 |
| `scale` | 由「分类 + 单位」推导 | STATE → 4；比率 → 2；其余 → 0 |
| `freq_text` | 由粒度推导 | DAILY → 每日08:00，HOURLY → 每小时，REALTIME → 实时 |
| `visibility` / `status` | 新增固定 `DRAFT` / `PAUSED` | 与页面文案一致：新增即草稿，审核发布后才能被规则引用 |
| `sql_text` | **不由平台生成** | 口径 SQL 正文属于大数据团队。种子里写的是带「待回填」标记的占位骨架；编辑接口**不碰这一列**，避免页面保存一次就把他们回填的内容抹掉。 |
| `numerator_desc` / `denominator_desc` | 不由平台生成 | 比率型口径必须能拆出分子分母，平台不猜。 |
| `domain_code` | 不由平台生成 | 见 `md_data.sql` 头部 [4]，待业务确认。 |

---

## 二、接口契约

前端 `src/api/indicators.ts` 声明的 5 个接口，全部有实现：

| 方法 | 路径 | 返回 |
|---|---|---|
| GET | `/api/indicators?project=X` | `IndicatorSummary[]`（裸数组） |
| GET | `/api/indicators/{id}` | `IndicatorDetail` |
| POST | `/api/indicators` | `IndicatorSummary` |
| PUT | `/api/indicators/{id}` | `IndicatorSummary`（本次补齐：原来前端「编辑」走的是新增，会变成加副本） |
| DELETE | `/api/indicators/{id}` | `{"id":n,"deleted":true}` |
| POST | `/api/indicators/{id}/check` | `{"ok":bool,"note":"...","source":"...","at":"..."}` |

三个容易踩的坑，都已按前端的实际行为对齐：

1. **双前缀**：同一套接口同时挂在 `/api/indicators`（前端契约）与 `/data/indicators`（直连服务 / 运维脚本）。
   网关那边为 `/api/indicators/**` 单独加了一条路由（`GatewayRoutesConfig`），并在
   `md.gateway.platform-prefixes` 登记了 `/api/indicators/ -> data`。
2. **不加 `R` 包装**：前端 `apiJson<T>` 直接反序列化，包一层 `{code,msg,data}` 会让字段全变 undefined
   （agent-platform 的 `AgentController` 也是裸 JSON）。
3. **错误体用 `message` 字段**：前端 `readApiError` 只认 `error` / `message`；
   同时必须用**真实状态码**（4xx/5xx），因为 `apiResponse` 只在 `!response.ok` 时抛错 ——
   返回 200 的失败响应会被当成成功，页面刷新后数据没变，用户以为「保存没生效」。
   见 `DataPlatformExceptionHandler`。
4. **DELETE 必须返回 JSON 体**：前端 `deleteIndicator` 走 `apiJson`，一定会 `response.json()`，
   204/空体会在「后端已删成功」之后抛异常。

字段级对照（`IndicatorSummary` / `IndicatorDetail` → 数据来源）：

| 页面字段 | 来源 |
|---|---|
| `id/name/desc/type/granularity/freq/project/table/sql/status/unit/owner/tags/visibility/updatedAt` | `metric_def`（+ `metric_tag`） |
| `ruleCount` / `ruleIds` | `alert_rule_condition` JOIN `alert_rule`，只统计 `enabled=1` |
| `baseValue` | `metric_fact` 最新未下钻行的 `value_num`（数值型）或 `value_code`（状态型）；**无数据为 `null`，不写 0** |
| `series` | `metric_fact` 近 7 个业务日的**逐日聚合**（见下节）；状态型恒为空 |
| `lineage.upstream/downstream` | `metric_lineage`（只给真实存在的节点，不推导补全） |
| `sqlText` | `metric_def.sql_text`；为空时返回带说明的占位文本 |
| `lastCheck` | `metric_check_log` 最新一行；**永不为 `null`**（前端直接读 `lastCheck.ok`，给 null 会白屏） |

### 走势序列的聚合规则（`MetricDailyAggregator`）

逐日一个点，规则取决于 `agg_type`，不是无脑取末值：

| agg_type | 当日口径 |
|---|---|
| SUM / COUNT | 当日所有未下钻行相加 |
| AVG | 当日平均 |
| LAST | 当日末值（按 `stat_time`） |
| MAX | 当日最大 |
| RATIO | `sum(numerator) / sum(denominator) * 100` |

三条硬规则：

- **比率不能用百分比求平均**：`avg(50%, 45%) ≠ (1+90)/(2+200)`。必须回到分子分母重算；
  分子分母不齐时**跳过该日**，绝不退化成取末值 —— 换口径补一个点比少一个点更坏。
- **缺数据不补点**：没有数据的业务日不出现在序列里。补 0 会被读成「指标掉到 0」。
- 窗口右端锚在**该指标最新有数据的业务日**（不是服务器当天），因此不会因上游延迟而把整个窗口拉空。

---

## 三、三道保护

1. **站点**：`X-Project` / `?project=` / 请求体 `project` 三处必须一致，不一致直接 400（`ProjectScope`）。
   跨站点写是本领域最严重的错误：Ghana 的指标写进 Uganda 的字典后，告警会拿 Uganda 的阈值评估 Ghana 的值，
   而两边都「看起来有数据」。详情/删除/自检对非本站点的指标一律返回 **404**（不是 403），不泄露别的站点有哪些指标。
2. **编码唯一**：`(project_code, metric_code)` 唯一。新增时撞码返回 409，并说明编码是从 SQL 路径的文件名来的。
   编辑**不允许改 `metric_code`**（契约键，改了等于换一条指标，历史事实与规则引用会集体错位）。

   只做到「不改编码」还不够：编辑时若把 `src_sql_path` 指向另一个脚本，展示用的口径脚本与同步链路
   实际取数的脚本就分家了 —— 而 `metric_code` 既不在接口返回里、页面上也没有这一列，看页面的人
   没有任何线索发现，排查时会去读一个与取数无关的 SQL（真库上复现过：编码 `smoke_reg_rate`，
   路径已被改成 `etl/ug/totally_other_script.sql`）。因此编辑时校验
   **`metric_code == derive(src_sql_path)`**：换目录放行，换脚本名一律 400 并给出改正办法。
3. **引用保护**：
   - 删除：被启用规则引用 → 409 并列出规则 ID。删掉会让规则「取不到值」而不是报错，表现成「规则不再触发」。
   - 编辑：被引用时不允许改**会改变取值语义**的字段（类型 / 值形态 / 聚合语义 / 粒度 / 单位 / 宽表 / 口径 SQL 路径）。
     名称、说明、负责团队、标签可以照改（改错字没必要逼用户去解绑规则）。

---

## 四、自检（`/check`）到底检查了什么

`IndicatorCheckRsp.source` 目前恒为 `LOCAL_CHAIN`，检查三件事，**全离线**：

1. 字典可评估：`visibility=PUBLISHED` 且 `status` 不是 `OFFLINE` / `PAUSED`；
2. `metric_fact` 里有没有该指标的数据；
3. 新鲜度：最新数据点的 `stat_time_utc` 距现在是否超过该粒度配置的 `stale-after`。

**必须用 `stat_time_utc` 判新鲜度**：`stat_time` 是区域本地墙上时间，
拿它和服务器时间相减等于跨时区做减法（Uganda UTC+3 会凭空多出 3 小时）。
UTC 列为空时**判不通过**并说明原因，不猜。

结论文本里固定带一句「本次只检查了本地权威层，未请求远端 Magic API」——
只查了本地却说「连通正常」，会让人误以为远端也通了。

---

## 五、验证方式与证据

| 层次 | 手段 | 结果 |
|---|---|---|
| 单测 / 契约测试 | `mvn -U clean install` | 132 条全绿（md-data-server 114 + md-data-model 18；其中 `IndicatorServiceImplTest` 32 条、`IndicatorControllerContractTest` 11 条锁字段集与状态码、`DataPlatformExceptionHandlerTest` 3 条锁 404/405/500 的兜底映射） |
| DDL 语法 | node-sql-parser（MySQL 方言） | `md_data.sql` 20/20 语句解析通过。同一脚本对 Java 文本块的提取有 3 处截断（`check.js` 的正则局限，非 SQL 报错），那几条以真库结果为准 |
| **真库** | 共享开发 MySQL 8.0.20（与 agent-platform 同库服务器），建 `md-data-platform` 后执行 `docs/data/db/md_data.sql` | 12 张表建成；57 指标 / 69 标签 / 57 血缘 |
| **数据层真库验收** | `RepositoryIT`（默认不跑，`MD_DATA_IT=true` 打开） | **10/10 全绿**（含 3 处 `AS new` upsert）；见下 |
| **实机接口** | `java -jar` 起服务 + 真实 HTTP 请求 | CRUD 全链路通过 |

`RepositoryIT` 存在的原因：单测全部 mock，**证明不了列映射** —— SQL 列名写错、`@Results` 少一列、
枚举存错值，mock 一律照过。它打真库、逐条校验列清单与参数绑定：

```powershell
cd data-platform
$env:MD_DATA_IT='true'
mvn -U -o clean test '-Dtest=RepositoryIT' '-Dsurefire.failIfNoSpecifiedTests=false'
```

2026-09 实测结论（目标库 = 共享开发 MySQL 8.0.20）：

- **10/10 全绿**，含那 3 处 `AS new` upsert —— 说明列清单、参数绑定、`@Results`/`@ConstructorArgs`
  映射、枚举映射、字段策略都正确，`AS new` 在目标库上可用。跑完复查共享库零残留
  （`RepositoryIT` 前后各清一次，只写 `@BeforeEach` 会把最后一条用例的数据留在库里）。
- 早前在本地 MariaDB 11.4.4 上的对照结论仍成立：降级成 `ON DUPLICATE KEY UPDATE col = VALUES(col)`
  是 10/10；换回 `AS new` 则是 **7 过 3 错**，3 个错**全部**是 `AS new` 语法错误，不是代码 bug。
  选型若考虑 MariaDB 必须改写这 3 处（见 ARCHITECTURE.md 前置条件）。
- **必须 `clean`**（或紧接一次干净构建）：Windows 句柄会让增量构建不刷新 class，
  拿到的是上一次编译的 SQL（曾因此误判「全绿」）。
- 顺带证实的库约束：`MetricDayCoverageRepository.save` 传 `localDimRows = null` 会硬报
  `Column 'local_dim_rows' cannot be null`（NOT NULL 列）—— 与旧 `JdbcTemplate` 实现行为一致，不是回归。

真库上跑过的（不是「应该可以」）：

- 建库：12 张表；57 指标 / 69 标签 / 57 血缘；`indicator_kind` 回填 41 NUMERIC + 13 STATE + 3 STATISTICAL = 57。
- **DDL 连跑两次都是 0 报错、行数不变**（种子用 `ON DUPLICATE KEY UPDATE` 降级成空更新，不覆盖已改过的行）。
  在此之前的版本重跑会报 5 处 `ERROR 1062 Duplicate entry` —— 而「既有库」恰恰是要重跑的场景。
- CRUD：新增（`DRAFT`+`PAUSED`，编码、`agg_type=RATIO`、`scale=2` 均由文件名与单位推出）→ 撞码 409 →
  详情 → 编辑换目录 200 → 编辑换脚本名 400 → 非法类型 400 → 自检 200 → 删除 200 → 再删 404。
- 取值链路：给 `reg_success_rate` 灌 7 天 `metric_fact` 后，列表 `baseValue=89.473684`
  （取的是 `ALL/ALL` 行；同一天 `dim_channel='MOMO'` 的 50.0 没被选中），详情 `series` 7 个点逐日重算，
  没有数据的指标 `baseValue=null`（不是 0）。
- 自检：`stat_time_utc` 距今 2 小时 52 分 < 26h → `ok=true`。同一份数据若误用 `stat_time`（Kampala 08:00）
  会算成 5 小时 52 分 —— 这个偏差就是「必须用 UTC 列」要挡的东西。
- 参数校验（非法类型 / 非法粒度 / 编码推不出 / 缺站点 / 站点不一致 / 坏 JSON）全部 4xx，
  **没有一个变成 500**。这依赖「先校验、后开事务」：`@Transactional` 打在 service 入口会在方法体执行前
  就要数据库连接，MySQL 不可用时 400 会变成 500 + 连接异常堆栈。写事务因此收在 `IndicatorWriteService`。

**没覆盖的**：Doris 本身（只验了本地权威层，未连任何区域 Doris）；`CheckSource.REMOTE_PROBE`；
ES 派生层（链路②）。

---

## 六、未做与待办

- **远端探活**（`CheckSource.REMOTE_PROBE`）未实现：经 Magic API 对区域 Doris 做最小查询。
  优先级不高：远端通不通最终由同步链路暴露，而告警只看本地权威层。
- **告警规则表是最小占位**。`alert_rule` / `alert_rule_condition` 只声明引用关系所需的最小列，
  不含 threshold / op / receivers / channels / cycle。规则模块落地时以它的定义为准并替换这段 DDL，
  届时只需同步改 `AlertRuleRefMapper`（引用查询）与 `IndicatorRepository.delete` 的引用检查
  （两者都只依赖「哪些启用规则引用了哪个指标」，接口形态不变）。
- **审核发布流程未做**：`visibility` 目前只能靠直接改库或后续接口从 DRAFT 变 PUBLISHED，
  页面上没有「发布」按钮。新增的指标因此会一直停在草稿态（自检也会如实报告草稿不可评估）。
- **`domain_code` / `metric_dim_scope` 仍为空**，见 `md_data.sql` 头部 [4][5]。
- **既有库需手工 ALTER** 加 `indicator_kind` / `sql_text` 两列，语句在 `md_data.sql` 末尾「附：既有库增量升级」。
  除这两条 ALTER 外，整份 `md_data.sql` 在既有库上重跑是安全的（已连跑两次验证）。

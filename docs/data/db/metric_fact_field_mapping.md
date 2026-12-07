# 指标取值字段对照表（Doris 契约层 ⇄ MySQL 权威层 ⇄ ES 派生层）

配套：`docs/data/db/doris_metric_fact.sql`（契约）、`docs/data/db/md_data.sql`（权威 + 游标）、
`docs/data/es/metric_fact_index_template.json`（派生）、`docs/data/contract/metric_fact_contract.md`（跨团队约定）。

阅读顺序建议：先看 [0 三层定位]，再看 [1 三列对照]，最后重点 review [3 刻意不做的字段]。

---

## 0. 三层定位

| 层 | 位置 | 角色 | 谁写 | 谁读 | 这一层挂了会怎样 |
|---|---|---|---|---|---|
| 契约层 | 各区域 Doris `ads.metric_fact` | 原始事实，**唯一口径来源** | 大数据团队 | data-platform（只读） | 本地拿不到新数，告警按「旧水位」跳过评估 |
| 权威层 | 本地 MySQL `md-data-platform.metric_fact` | **告警唯一读取源**（source of truth） | 本平台同步任务① | 告警引擎、ES 复制任务② | 告警停摆——这是唯一的关键路径 |
| 派生层 | 本地 ES `metric_fact_*` | 报表 / 探索 / 归因 | 本平台复制任务② | 报表中心、数据分析、AI 归因 | 只少报表能力；**告警不受影响**，可随时从 MySQL 全量重建 |

三条必须守住的边界：

1. **告警绝不读 ES。** 一旦告警读 ES，ES 就从「可丢弃的派生层」变成关键路径，跨区域多数据源同步的收益全部归零。
2. **派生计算只在 MySQL 做、单向复制到 ES，绝不回写 Doris。** 回写就等于又造了第二套口径。
3. **同步层不做业务转换。** 只做「照抄 + 时区换算 + 字典冗余展开」三件事，不在这里改口径、补空值、改单位。

---

## 1. 三列对照

`—` = 该层没有这个字段。Doris 侧列名/类型以 `doris_metric_fact.sql` 为准，任何改动都要先改那份契约。

### A 组：业务键与维度（三边同义、同名）

| # | Doris `ads.metric_fact` | MySQL `md-data-platform.metric_fact` | ES `metric_fact_*` | 说明 |
|---|---|---|---|---|
| A1 | `stat_date` DATE | `stat_date` DATE | `stat_date` `keyword`（`yyyy-MM-dd`） | 业务日，区域本地日历日；**不做时区换算**，就是对齐用的「第几天」 |
| A2 | `project_code` VARCHAR(32) | 同 | `project_code` `keyword` | 站点：`MTN-Uganda` / `MTN-Ghana`。区域即站点，不再单独设 region 列 |
| A3 | `metric_code` VARCHAR(64) | 同 | `metric_code` `keyword` | 与 `metric_def.metric_code` 对齐，**不引用中文名** |
| A4 | `grain` VARCHAR(16) | 同 | `grain` `keyword` | `REALTIME` / `HOURLY` / `DAILY` |
| A5 | `stat_time` DATETIME | 同 | `stat_time` `date`（带偏移 ISO） | 数据时点。日级=00:00:00，小时级=整点，实时=采集时刻。**区域本地墙上时间** |
| A6 | `dim_channel` VARCHAR(32) | 同 + `NOT NULL DEFAULT 'ALL'` | `dim_channel` `keyword` | `ALL` = 未下钻 |
| A7 | `dim_customer_segment` VARCHAR(32) | 同 + `NOT NULL DEFAULT 'ALL'` | `dim_customer_segment` `keyword` | 同上 |

唯一性：`(A1..A7)` 在 Doris 是 UNIQUE KEY，在 MySQL 是 `uk_metric_fact`。
**三边同一把键**，所以 upsert 幂等、重放安全。

### B 组：取值

| # | Doris | MySQL | ES | 说明 |
|---|---|---|---|---|
| B1 | `value_num` DECIMAL(24,6) | 同 | `value_num` `scaled_float(1e6)` | 数值/比率/统计值。**RATIO 存百分数**（98.5 表示 98.5%） |
| B2 | `value_code` VARCHAR(64) | 同 | `value_code` `keyword` | 状态枚举值，取值受 `metric_state_enum` 约束 |
| B3 | `numerator` DECIMAL(24,6) | 同 | `numerator` `scaled_float(1e6)` | 比率型分子（绝对值，非百分数） |
| B4 | `denominator` DECIMAL(24,6) | 同 | `denominator` `scaled_float(1e6)` | 比率型分母 |

B1 与 B2 互斥：`value_type=NUMBER` 用 B1，`value_type=STATE` 用 B2。同列为空不是 0，是「这个指标本来就不长这样」。

### C 组：溯源元数据

| # | Doris | MySQL | ES | 说明 |
|---|---|---|---|---|
| C1 | `etl_batch_id` VARCHAR(64) | 同 | `etl_batch_id` `keyword` | 大数据团队批次号，排查/重跑用 |
| C2 | `calc_version` VARCHAR(32) | 同 | `calc_version` `keyword` | 口径版本；改口径必须 bump |
| C3 | `etl_time` DATETIME | 同 | `etl_time` `date`（带偏移 ISO） | 上游写入时刻。**增量同步游标就是它**；补数时与 `stat_time` 相差很远 |

### D 组：MySQL 本地附加（时区可比较性）

| # | Doris | MySQL | ES | 说明 |
|---|---|---|---|---|
| D1 | — | `stat_time_utc` DATETIME | — | `stat_time` 换算到 UTC。跨区域排序/对齐用它 |
| D2 | — | `etl_time_utc` DATETIME | — | `etl_time` 换算到 UTC。跨区域比较新鲜度用它 |
| D3 | — | `project_tz` VARCHAR(64) | — | 换算依据（如 `Africa/Kampala`）。**审计用**：时区规则变了，能反查当年按什么算的 |

ES 不再单独存 UTC 列：`stat_time`/`etl_time` 写入的是**带偏移的 ISO 字符串**（`2026-09-22T00:00:00+03:00`），
ES 内部按 epoch 存储，排序/范围天然是同一条绝对时间轴，再存一份 UTC 是冗余。

### E 组：字典冗余（MySQL 展开、ES 消费）

这些字段来自 `metric_def`，取值层面是「抄来的」。存在的唯一理由是 **ES 不能 join**，
报表要按领域分组、按单位格式化、AI 归因要按指标名模糊搜，都必须字段自带。

| # | Doris | MySQL | ES | 说明 |
|---|---|---|---|---|
| E1 | — | `metric_name` VARCHAR(128) | `metric_name` `text` + `.keyword` | text 供模糊搜，`.keyword` 供精确聚合/排序 |
| E2 | — | `domain_code` VARCHAR(16) NULL | `domain_code` `keyword` | 领域，报表分组用 |
| E3 | — | `value_type` VARCHAR(16) | `value_type` `keyword` | `NUMBER` / `STATE` |
| E4 | — | `agg_type` VARCHAR(16) | `agg_type` `keyword` | `SUM` / `COUNT` / `RATIO` / `AVG` / `LAST` / `MAX`。**报表聚合语义的唯一依据** |
| E5 | — | `unit` VARCHAR(16) NULL | `unit` `keyword` | `%` / `元` / `笔` / `人` / `ms` / `次` / `条` |
| E6 | — | `scale` TINYINT | `scale` `integer` | 展示小数位 |

冗余的代价是**漂移**：字典改了、历史事实行的冗余列没跟着改，就会出现「同一 metric_code 两个 unit」。
所以字典变更必须触发一次**冗余列回刷**（按 `metric_code` 批量 UPDATE，不碰 B/C 组值列）。

### F 组：审计

| # | Doris | MySQL | ES | 说明 |
|---|---|---|---|---|
| F1 | — | `created_at` DATETIME | — | 本平台首次入库时刻 |
| F2 | — | `updated_at` DATETIME | — | **业务列最近一次真实变化**的时刻，同时是「MySQL→ES」增量复制的游标 |

F2 有个硬约束（落在 DDL 的 `ON UPDATE CURRENT_TIMESTAMP` 上）：
**upsert 的 `UPDATE` 子句里不许出现 `updated_at`，也不许出现任何「每次同步都会变」的列。**
MySQL 只在「至少一列的值真的变了」时才推进 `ON UPDATE` 时间戳——这正是我们要的语义：
值没变 → 时间戳不动 → ES 复制任务不会重复搬同一行。
反过来，如果表里塞了 `synced_at`/`sync_batch_id` 这种每次都写的列，`updated_at` 每轮都跳，增量复制就退化成全量复制。见 [3.5]。

---

## 2. 为什么说「一张表」成立，但物理上不等同

业务语义上三层是**同一条事实记录**：同一把业务键、同一批值字段、`calc_version` 区分口径、按 `stat_date` 切。
但物理上：

- Doris = **子集**。只有 A/B/C 组，因为它对下游的展示需求零责任。
- MySQL = **超集**。多了 D（时区）、E（字典冗余）、F（审计）。
- ES = **另一个子集 + 类型妥协**。有 A/B/C/E，没有 D/F；DECIMAL 降级为 `scaled_float`。

所以「加字段」时先问一句：**这个字段属于哪一组？** 属于 B/C 组 → 改 Doris 契约（要大数据团队点头）；
属于 D/E/F 组 → 本平台内部加，不动契约。

---

## 3. 刻意不进的字段（这份文档最该 review 的部分）

### 3.1 不做逻辑删除 / `is_latest`

不设 `deleted`、`is_latest`、`version_no`。**用「覆盖」代替「版本链」** ——
代价是补数要动整个日期片，收益是永远不存在「两条都是最新」的歧义行。

但**「覆盖」有两种粒度**，用途完全不同，实现里是两条独立代码路径（见 `MetricFactRepository` 类注释）：

| 层 | 日常增量（主路径） | 整片覆盖（首次装载 / 口径变更 / 修复 / 人工对账） |
|---|---|---|
| Doris | ETL 自行 upsert | `INSERT OVERWRITE` 覆盖当天分区 |
| MySQL | `INSERT ... ON DUPLICATE KEY UPDATE`，**不删任何行** | 按 `(project_code, grain, stat_date)` 事务内 `DELETE` + 批量 `INSERT` |
| ES | 按业务键当 `_id` 覆盖写入 | 删掉 `metric_fact-{yyyyMMdd}` 整个日索引后重放 |

> ⚠️ **增量路径绝不能用「先删整天再插入」。** 增量只带回*变更过*的行，
> 拿它去覆盖整天会把这一天其它没变的指标全部删掉 —— 一次「看起来成功」的同步
> 就能抹掉当天大部分指标，而且告警会因「没有数据」静默跳过（或更糟：报缺数）。
> 这也是为什么增量路径的游标必须是 `etl_time` / `updated_at` 而不是 `stat_date`：
> 按 `stat_date` 取切片会让人误以为每次都拿到了整天数据。

### 3.2 不存派生比率（如 `ratio_pct` 的加权结果）

很多人想把「7 日均」「加权比率」物化成一列。不做，理由：
`avg(单日比率) ≠ sum(分子)/sum(分母)`，一旦物化，跨维度/跨时间的汇总就会有第二套口径，
且两套口径必然在某次补数后对不上。B3/B4 已经把分子分母留下了，**随时能算，且算出来唯一**。

ES 侧同理：不物化加权比，用 `bucket_script` 现场算（模板见 `metric_fact_index_template.json` 的注释段）。

### 3.3 不存格式化文案（如 `display_value = "98.5%"`）

格式化是展示层职责。物化它意味着「改个小数位要回刷全部历史」。
展示规则由 `metric_def`（`unit`/`scale`）+ 前端 `lib/format.ts` 决定。

### 3.4 不存告警状态

`is_anomaly` / `alert_level` / `last_trigger_at` 一律不进事实表。事实表是**只读事实**，
告警状态是平台运行数据，归告警自己的表。混在一起的后果是：事实表变成可写状态机，
补数覆盖那天分区会顺手抹掉告警状态。

### 3.5 不存同步元数据（`synced_at` / `sync_batch_id`）

这条是上一条的推论，也是 [F2] 的前提。同步批次信息全部搬到 `metric_sync_cursor` / `metric_day_coverage`。
需要的排查能力（「这行是哪一批灌进来的」）通过 `etl_batch_id`（上游批次）+ 游标表的 `last_batch_id` 组合还原，够用。

### 3.6 不存长文本

`metric_desc`、口径 SQL 正文、血缘 JSON 只在 `metric_def` 里存一份。事实表存宽文本会让行宽膨胀百倍，
而 Doris/ES 都不靠这些列做过滤。

### 3.7 不做 `is_ready`

「某天数据到齐了没」是 `metric_day_coverage` 的职责，不是每行事实的职责——
放在事实行上要么重复 3 万次，要么还得再更新一次所有行（顺带污染 `updated_at`）。

---

## 4. ES 类型选择理由

### 4.1 数值用 `scaled_float(1e6)` 而不是 `double`

ES 没有 DECIMAL，`double` 是二进制浮点，`0.1 + 0.2` 这类误差在宏观报表上会变成末位跳字。
`scaled_float` 内部存 long（值 × 1e6 四舍五入），与 `DECIMAL(24,6)` 的精度语义一致，且比 `double` 省一半空间。

上限校验：long 最大值 9.22e18，除以 1e6 得约 **9.22e12**。当前最大指标是「在贷余额」3.56e8，**余量约 2.6 万倍**。
若将来出现超过 9.22e12 的指标（如累计放款额按分计），必须改 `scaling_factor` 或改 `long`——**这是有上限的类型，需在契约里守住**。

### 4.2 `keyword` 不用 `text`（除 `metric_name`）

维度值、编码、枚举都来自受控集合，要的是精确过滤 + 聚合，`text` 会走分词、聚合还要 fielddata，得不偿失。
只有 `metric_name` 需要被 AI 归因按关键词搜，所以它双类型。

### 4.3 `date` 显式声明 format，且写入带偏移 ISO

ES 的 `date` 遇到无时区的 `"2026-09-22 00:00:00"` 会**默认按 UTC 解析**：
Uganda 的业务日 00:00 会被存成前一天 21:00，按日聚合直接串桶。
所以 `stat_time`/`etl_time` 一律写带偏移的 ISO，`stat_date` 则统一用 `yyyy-MM-dd` 且**只当业务日标签用**，不做时间轴运算。

### 4.4 `stat_date` 用 `keyword` 而不是 `date`（反直觉，但更安全）

直觉上业务日应该用 `date`。不这么做，因为 `date` 会主动**邀请**三类错误：

1. `date_histogram` 默认按 **UTC** 切桶。Uganda 的 09-22 00:00 是 UTC 09-21 21:00，
   会被切进 09-21 那个桶——跨区域共用一条查询时**必然串桶**，且要按区域传不同 `time_zone` 才能修，
   而单条跨区域查询根本没法传两个时区。
2. 日期数学（`now-7d/d`）算出来的是 UTC 的「昨天」，
   和区域本地日历日不是一回事（Uganda 早上 08:00 时，UTC 那侧还算前一天）。
3. `terms` 聚合在 `date` 字段上必须显式带 `format`，漏了就返回 epoch 毫秒，前端得再转一次。

用 `keyword` 后：

- 值就是 `"2026-09-22"` 字符串，`terms` 直接出人话，前端零转换；
- 范围查询按字典序比较，对 `yyyy-MM-dd` 恰好等价于按日期比较，`gte: "2026-09-16"` 照常可用；
- **写不出 `date_histogram`**，上面三类错误在编译期就被结构上排除——这正是我们想要的「防呆」。

需要时间轴的时候用 `stat_time`（带偏移的 ISO，绝对时间轴正确），需要业务日对齐的时候用 `stat_date`。
两者职责不重叠。

---

## 5. 时区约定（跨区域最容易出错的地方）

| 项 | 约定 |
|---|---|
| 区域时区 | `MTN-Uganda` = `Africa/Kampala`（EAT，UTC+3）；`MTN-Ghana` = `Africa/Accra`（GMT，UTC+0）。两者都不实行夏令时 |
| Doris `stat_time`/`etl_time` | **区域本地墙上时间**，不带时区 |
| MySQL | local 列照抄 Doris；同时算 `*_utc` 两列 + `project_tz` |
| ES | `stat_time`/`etl_time` = 带偏移 ISO；`stat_date` = 纯业务日 |
| 业务日边界 | 由**区域本地**日历日决定（Uganda 的 09-22 和 Ghana 的 09-22 是两个不同的绝对时间窗，相差 3 小时） |

推论：**永远不要拿两个区域的 `stat_time` 直接比大小**，要么都用 `*_utc`，要么都按 `stat_date` 对齐。

---

## 6. 变更流程

| 变更类型 | 要不要动大数据团队 | 动作 |
|---|---|---|
| 新增指标 | 要 | `metric_def` 插字典行 → Doris 侧确认口径与 `metric_code` → 同步任务自动带过来 |
| 新增维度列 | 要 | 改 Doris 契约（注意：key 列不可改，要建新表 + 全分区重灌）→ 改 MySQL DDL → 改 ES mapping → 回刷 |
| 改口径 | 要 | bump `calc_version`，**不覆盖旧值列**；新旧版本并存一段时间后下线旧版本 |
| 改字典（名称/单位/领域/小数位） | 不要 | 改 `metric_def` → 触发冗余列回刷（只 UPDATE E 组列） |
| 改 ES 类型/加 ES 字段 | 不要 | 改索引模板 → 从 MySQL 全量重建索引（派生层可丢弃，这是设计给的自由） |

---

## 7. 落地顺序

1. 大数据团队按 `doris_metric_fact.sql` 建表 + 约定 `etl_time` 增量可用（见契约文档）。
2. 本地执行 `md_data.sql` 建字典表 + 权威表 + 游标表 + 到齐表。
3. 部署 `metric_fact_index_template.json` 建 ES 模板（`PUT _index_template/metric_fact`）。
4. 跑通同步任务①（Doris→MySQL），核对行数与 `metric_day_coverage`。
5. 跑通复制任务②（MySQL→ES），核对金额类指标的 `sum(value_num)` 与 MySQL 一致。

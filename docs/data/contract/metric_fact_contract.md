# 指标取值数据契约（data-platform ⇄ 大数据团队）

**契约表**：`docs/data/db/doris_metric_fact.sql`（`ads.metric_fact` / `ads.metric_etl_batch`）
**字段级对照**：`docs/data/db/metric_fact_field_mapping.md`
**状态**：待双方确认。带 ⚠️ 的条目是**必须先确认再实施**的阻塞项。

## 1. 角色与数据流

| 角色 | 职责 |
|---|---|
| 大数据团队 | 按口径计算指标，写入 `ads.metric_fact`；登记批次到齐状态到 `ads.metric_etl_batch` |
| data-platform | **只读**这两张表；按 `etl_time` 增量拉取到本地 MySQL（权威层），再复制到 ES（报表层） |

我们通过 **Magic API** 执行 SQL 读取（每个区域一个 endpoint）。**这是唯一的读取通道**，
没有直连、没有 Socket、没有文件交换。

```
区域 Doris (ads.metric_fact)
     │  data-platform 每 5~15 分钟，按 (project_code, grain) 增量拉取
     ▼
本地 MySQL (md-data-platform.metric_fact)   ← 告警引擎读这里，不依赖跨区域网络实时可用
     ▼
本地 ES (metric_fact-{yyyyMMdd})   ← 报表/探索/归因
```

**为什么要本地化一层**：区域网络抖动时，告警不能因为"查不到远端数据"而静默漏报。
本地化后，远端短暂不可用只会让本地数据"变旧"，而"变旧"是**可检测、可跳过**的（见第 5 节）。

## 2. 增量同步前提（⚠️ 最关键，决定方案是否可行）

我们不按 `stat_date` 取数，而是**按 `etl_time` 增量拉取**：

```sql
SELECT stat_date, project_code, metric_code, grain, stat_time,
       dim_channel, dim_customer_segment,
       value_num, value_code, numerator, denominator,
       etl_batch_id, calc_version, etl_time
FROM ads.metric_fact
WHERE project_code = 'MTN-Uganda'
  AND grain        = 'DAILY'
  AND stat_date   >= DATE_SUB(CURDATE(), INTERVAL 90 DAY)   -- 分区裁剪
  AND etl_time    >= '2026-09-22 07:31:00'                  -- 本地水位（高水位游标）
ORDER BY etl_time
LIMIT 5001;                                                -- 多取 1 行用于检测截断
```

要让这套机制成立，**必须同时满足以下 5 条**：

| # | 要求 | 为什么 |
|---|---|---|
| 2.1 | `etl_time` 是该行数据**最后一次被写入/更新的时刻**（`NOW()` 之类），**不是** `stat_time`、不是分区日期、不是固定值 | 用固定值或业务时间会导致：① 补数（重算历史某天）永远拉不到；② 每次退化成全量重拉 |
| 2.2 | 同一行**重算后 `etl_time` 必须变大**（UPDATE 时要刷新它） | 否则上游改了值、我们永远不知道，形成**静默不一致** |
| 2.3 | 能按 `etl_time` 范围高效过滤 | 见 [2.3 索引](#23-索引待确认-) |
| 2.4 | 单次查询结果**可控**（能稳定支撑分批） | Magic API 有行数上限，一次拉不完会**静默截断**（我们已加 `LIMIT+1` 探测，但请你们知道这个约束） |
| 2.5 | **补数（重跑历史分区）也要推进 `etl_time`** | "重算 90 天前"是我们必须能感知的事件，否则报表一直显示旧值 |

### 2.3 索引（⚠️ 待确认）

契约表里已加：

```sql
INDEX idx_etl_time (`etl_time`) USING INVERTED
```

**请确认目标 Doris 版本支持对 `DATETIME` 列建 INVERTED INDEX。**
若不支持，替代方案是：我们只回看最近 N 天分区（`stat_date >= today - N`），
并把"超出 N 天的补数"改成**人工触发的一次性全量对账**。请告诉我们 N 取多少合适（我们建议 90）。

### 2.4 拉取量与频率（供你们评估压力）

按当前 57 个指标 / 2 个站点估算，若只物化 `dim_channel` + `dim_customer_segment` 两个维度：

```
单站点单日行数 ≈ 57 × (1 + 渠道数 + 客群数) ≈ 57 × 11 ≈ 630 行
全站点单日     ≈ 1.3k 行；一年 ≈ 47 万行
```

频率：`REALTIME` 粒度 1 分钟、`HOURLY` 5 分钟、`DAILY` 15 分钟各拉一次
（每个站点每个粒度一次，**不是**每个指标一次），合计约 **2.5 次请求/分钟/站点**。
增量拉取在无新数据时返回 0 行，压力主要在 Doris 侧的过滤扫描上——这正是 [2.3] 索引的必要性。

我们对截断的处理方式（供你们判断限流策略）：请求 `LIMIT n+1`，并用返回体里的 `total` 交叉校验。
若**窗口级**触达上限，会自动降级成**按天拆分重查**（首次装载时会出现）；
若**单日**仍触达上限，我们**不写入、不推进水位**并报 ALERT —— 宁可重拉，也不写残缺快照。
因此请保证单日单粒度的行数不超过 `fetch-limit`（默认 5000，可调）。

## 3. 表和字段约定

完整 DDL 见 `docs/data/db/doris_metric_fact.sql`，字段含义见 `docs/data/db/metric_fact_field_mapping.md`。
这里只列**容易踩的约定**。

### 3.1 唯一键

```sql
UNIQUE KEY(`stat_date`, `project_code`, `metric_code`, `grain`, `stat_time`,
           `dim_channel`, `dim_customer_segment`)
```

- 这 **7 列就是业务主键**。同一组合**不允许出现两行**（含"一行为最新、一行为历史"这种）。
- 我们的本地表用**完全一样**的 7 列做唯一键，因此重复拉取幂等（upsert，不产生重复行）。
- 重算某天请用**分区整体覆盖**（`INSERT OVERWRITE`）。若同一天分区由多个任务分别覆盖会互相冲掉——
  ⚠️ **请确认"一天一个统一写入任务"是否成立**；若成立不了，必须改成增量 upsert 并显式删除
  该批次不再产生的行，请提前告知。

### 3.2 维度列与 'ALL' 哨兵

- `'ALL'` = 「该指标在这个维度上**未下钻**」
- 「该指标**不支持**这个维度」= 根本不写这一行（并在我们这边的 `metric_dim_scope` 里声明）
- ⚠️ 键列**不能设默认值**（Doris 限制），请 ETL **显式写 `'ALL'`**，不要写空串、不要写 `NULL`

**不要**把明细下钻（渠道 × 机型 × 地区 × 日期）写进这张表，那是数仓 DWS 层的职责。
本表只放"报表和告警要用的粗粒度事实"。

### 3.3 值列：value_num / value_code 互斥

| `metric_def.value_type` | 写哪一列 | 说明 |
|---|---|---|
| `NUMBER` | `value_num` | 数值、比率、统计值。**比率的单位是百分数**：98.5 表示 98.5%，请勿写 0.985 |
| `STATE` | `value_code` | 状态枚举字符串（如 `NORMAL` / `DOWN`），取值必须在我们字典里 |

### 3.4 比率型必须给分子分母（⚠️ 硬要求）

`agg_type = RATIO` 的指标，`numerator` / `denominator` **必填**（绝对值，不是百分数）。

原因：`avg(单日比率) ≠ sum(分子)/sum(分母)`。我们做 7 日均、跨维度汇总、跨站点对比时
**只用分子分母重算**。如果只有 `value_num`，那些汇总要么算错、要么只能"取最新值"，
报表口径会永久缺一块。

### 3.5 口径版本

- 口径变更必须 bump `calc_version`（如 `v3` → `v4`），**不要就地改历史行**。
- 新旧版本可以在一段时间内并存（我们按 `calc_version` 分组展示，可对比）。
- ⚠️ 请约定旧版本可下线的时间点——下线时我们做一次本地清理。

### 3.6 时区

- `stat_time` / `etl_time` 一律写**区域本地墙上时间**（Uganda = UTC+3，Ghana = UTC+0，两地均无夏令时）。
- `stat_date` 是**区域本地日历日**，和 `stat_time` 同源。
- **不要写 UTC**，也不要写服务器时区。若任务跑在 UTC 机器上，请显式转换到区域时区再写。
  我们会按 `project_code` 的时区做二次校验。

## 4. 禁止事项（都会造成"静默错数"）

| # | 禁止 | 正确做法 |
|---|---|---|
| 4.1 | 用 `0` 表示"没有数据" | **没有数据就不写行**。"缺失"和"值是 0"必须能区分——`0 < 90%` 会立刻打出一堆假 P0 告警 |
| 4.2 | 用 `NULL` 代替未下钻的维度 | 显式写 `'ALL'` |
| 4.3 | 同一业务键写多行 | 见 [3.1] |
| 4.4 | 补数时保留旧的 `etl_time` | 见 [2.5] |
| 4.5 | 中途改 `metric_code` | 改名 = 新指标。老 `metric_code` 要保留并置离线状态 |
| 4.6 | 静默改单位或小数位（如 `%` → 小数） | 单位在我们字典里；变更请提前通知，我们要回刷历史行的冗余列 |
| 4.7 | 只写 `metric_fact` 不写 `metric_etl_batch` | 见第 5 节：没有到齐状态，我们只能"保守跳过告警"，等于当天不告警 |

## 5. 批次到齐登记（ads.metric_etl_batch）

**这一节是告警正确性的前置条件，和事实表同等重要。**

场景：08:00 评估告警时，若上游晚点或只跑了一半，基于残缺数据评估会**误报或静默漏报**，
而且值本身"看起来完全合法"，事后最难查。

所以请在每个粒度、每个站点、每天**写一行**到齐状态：

| 字段 | 要求 |
|---|---|
| `status` | `RUNNING` / `SUCCESS` / `FAILED` / `PARTIAL`，**到齐后必须置 `SUCCESS`** |
| `expected_metric_cnt` | 本批**应有**指标数（不是实际写入数） |
| `loaded_metric_cnt` | 本批**实际写入**指标数 |
| `sla_deadline` | 约定到齐时间（如 `07:30`）。超过这个点还没 `SUCCESS`，我们会发运维通知 |
| `batch_id` | 唯一标识，与 `metric_fact.etl_batch_id` 对应 |

我们的闸门逻辑（本地 `metric_day_coverage` 表）：

```
is_ready = (upstream_status == 'SUCCESS')
        && (local_cnt >= expected_metric_cnt)
        && (未检测到截断)
```

`is_ready = 0` 时我们会**跳过该指标组的告警评估 + 发运维通知**，
**绝不**按缺失值比较阈值。所以：

> `status` 迟迟不置 `SUCCESS`，等价于我们当天不出告警。
> 一个"跑完了但忘了登记"的批次，对我们的实际影响是**当天告警全哑**。

## 6. ⚠️ 待确认清单（阻塞项，请逐条回复）

| # | 问题 | 我们的建议 |
|---|---|---|
| 6.1 | `etl_time` 能否按 [2.1]/[2.2] 语义提供（写入/更新时刻，重算也推进）？ | 这是整个增量方案的地基；不满足则退回"每天全量拉一天" |
| 6.2 | Doris 版本是否支持 `DATETIME` 列 INVERTED INDEX？不支持时回看窗口 N 取多少？ | `90` 天 |
| 6.3 | "一天一个统一写入任务"是否成立？（影响能否用 `INSERT OVERWRITE` 分区覆盖） | 希望成立 |
| 6.4 | 那 **10 个 REALTIME 粒度指标**（`business_eod_doris` 系列）实际是否也是**日终批**？ | 若实际是日终批，请把 `grain` 标成 `DAILY`。我们按 `REALTIME` 每分钟拉一个日终批是纯浪费，且会误导告警的时效预期 |
| 6.5 | 各指标**支持哪些维度**（`metric_dim_scope`）能否给出权威清单？ | 我们现在是从指标名猜的，且已知猜错（19 条被误判成漏斗类） |
| 6.6 | `agg_type`（SUM/AVG/LAST/RATIO）能否逐指标确认？ | 快照型和流量型是语义判断（"在贷余额"求和没意义），我们目前有 30 处标记待复核 |
| 6.7 | 比率型指标的分子分母口径能否补齐？ | 57 个指标里有 22 个比率型缺分子/分母口径 |
| 6.8 | 首批上线包含哪些 `metric_code`？ | 建议先上核心比率型指标（我们好准备字典与告警规则） |
| 6.9 | 每批次 `expected_metric_cnt` 的**准确值**如何确定？ | 需要一个权威来源，否则闸门会长期误判为"没到齐" |

## 7. 验收清单（双方各跑一遍，数字对上才算通）

| # | 验收项 | 通过标准 |
|---|---|---|
| 7.1 | 行数一致 | 本地 MySQL 与 Doris 在相同 (站点, 粒度, 业务日) 上 `COUNT(*)` 相等 |
| 7.2 | 指标覆盖率 | 本地 `COUNT(DISTINCT metric_code)` == `metric_etl_batch.expected_metric_cnt` |
| 7.3 | 抽查 5 个指标的 `value_num` | 逐值相等（比率型比对到 6 位小数） |
| 7.4 | 比率型分子分母 | 抽查 3 个比率型指标：`numerator`/`denominator` 非空，且 `value_num ≈ numerator/denominator*100` |
| 7.5 | 时区 | `stat_time` 与 `stat_date` 同为区域本地日历日；无 03:00 / 21:00 这类"看起来像 UTC 偏移"的整点 |
| 7.6 | 补数可感知 | 请你们重算某个历史日期，我们应在**一个同步周期内**看到该行 `etl_time` 变化并刷新本地值 |
| 7.7 | 到齐闸门 | 故意不置 `SUCCESS`：我们应"跳过该组告警 + 发运维通知"，且**不产生**误报 |

# ES 派生层使用说明（指标取值）

配套：`docs/data/es/metric_fact_index_template.json`（索引模板）、`docs/data/db/metric_fact_field_mapping.md`（字段对照）、
`docs/data/db/md_data.sql`（上游权威层）。

## 定位（先说清楚，避免误用）

```
各区域 Doris ──①Magic API──▶ 本地 MySQL ──②本地复制──▶ 本地 ES
               (契约层)        (权威层)                 (派生层)
                                  ▲                        ▲
                            告警只读这里            报表/探索/AI 归因读这里
```

- ES 是**可丢弃的派生层**：任何时候都能从 MySQL 按 `stat_date` 重灌，重建过程**不影响告警**。
- **告警引擎不得读 ES。** 一旦告警读 ES，ES 就从「可丢弃」变成关键路径，
  多区域同步架构的收益（故障隔离、可重建）全部作废。
- 本层**只读**：写入只来自复制任务②，不接受人工写、不接受其它服务写。

## 一、部署索引模板

```bash
curl -X PUT "http://{es-host}:9200/_index_template/metric_fact" \
     -H 'Content-Type: application/json' \
     --data-binary @docs/data/es/metric_fact_index_template.json
```

验证：

```bash
curl -s "http://{es-host}:9200/_index_template/metric_fact?pretty"
curl -s "http://{es-host}:9200/_index_template/_simulate/metric_fact-20990101?pretty"
```

> `_simulate` 用 `metric_fact-20990101` 这个**假索引名**就能看到最终 mapping，
> 不需要真的建索引，也不受"今天"影响。

## 二、索引命名与别名

| 项 | 约定 |
|---|---|
| 物理索引 | `metric_fact-{yyyyMMdd}`，**一天一个**，后缀就是 `stat_date` |
| 读别名 | `metric_fact` → 匹配 `metric_fact-*`（模板自动挂，新增索引自动纳入） |
| 写目标 | 复制任务②直接 bulk 到**具体索引名**（如 `metric_fact-20260922`），不走写别名 |
| 分片/副本 | 1 分片；`auto_expand_replicas: 0-1`——单节点自动 0 副本（集群不会 yellow），多节点自动 1 副本 |
| refresh | `30s`。指标报表的时效要求是分钟级，1s 刷新纯属浪费 segment |
| 压缩 | `best_compression`。与日志共集群时磁盘是稀缺资源，这项省 ~30% 空间 |

**为什么按天拆索引**，而不是一个大索引 + `is_latest` 标志：

补数（上游重算历史某天）在本层等价于「删掉那天索引 + 重建」，
一个原子动作搞定，**彻底不需要逻辑删除、版本链、`is_latest` 那套**。
代价是索引数量随天数增长（站点数 × 天）——但每天真正有数据的索引只有 3 个（3 个站点），量级极小。

**不要用写别名。** 模板里如果挂写别名，每个新索引都会带上它，
别名指向多个索引时写入会直接报错。让复制任务自己拼 `metric_fact-{stat_date}` 即可。

## 三、写入约定

- `stat_date` 写**字符串** `"2026-09-22"`（keyword），不要写 epoch。
- `stat_time` / `etl_time` 写**带偏移的 ISO**，如 `"2026-09-22T00:00:00+03:00"`。
  mapping 用的是 `strict_date_optional_time`，写成 `"2026-09-22 00:00:00"`（空格、无偏移）会**报错**——
  这是故意的：无偏移的时间被静默当成 UTC，会让 Uganda 的业务日整体前移 3 小时。
- `dynamic: strict`：出现模板里没有的字段会**报错**。加维度属于契约变更，
  必须同时改 Doris 契约 + MySQL DDL + 本模板 + 回灌，不允许被写数据"顺手"加出来。
- 金额/比率类字段是 `scaled_float(1e6)`，内部是 long。**上限约 9.22e12**
  （当前最大指标 3.56e8，余量约 2.6 万倍）。超过这个量级必须先改 `scaling_factor`。

## 四、重建（本层最常用的运维动作）

### 4.1 重建某一天（补数后）

```bash
# 1) 删索引（连带别名自动解除）
curl -X DELETE "http://{es-host}:9200/metric_fact-20260922"
# 2) 复制任务②以 stat_date=2026-09-22 重放 → 自动按模板重建该索引
```

因为 `metric_fact-*` 是模板匹配式别名，删了再建**不需要手工维护别名**。

### 4.2 全量重建（换 mapping / 换 scaling_factor / 怀疑数据漂移）

模板本身不含数据，改模板**不会**影响已有索引（ES 不支持改已有字段类型）。正确姿势：

1. 改 `metric_fact_index_template.json`，`_meta.version` +1，重新 PUT 模板；
2. **新建**索引时用新模板生效，旧索引保持旧 mapping（可查不可改）；
3. 需要统一时：逐日删除 + 从 MySQL 重放。全量重放时注意限速，别把 MySQL 和 ES 一起打满。

> 这就是"派生层可丢弃"的实际含义：**换 mapping 的成本 = 重放时间**，而不是数据迁移工程。

## 五、查询模板

### 5.1 近 7 天单指标加权比率（**不要**直接对 `value_num` 求平均）

`avg(单日比率) != sum(分子)/sum(分母)`。跨天/跨维度的汇总必须用分子分母重算：

```jsonc
POST metric_fact/_search
{
  "size": 0,
  "query": {
    "bool": {
      "filter": [
        { "term":  { "project_code": "MTN-Uganda" } },
        { "term":  { "metric_code": "reg_success_rate" } },
        { "term":  { "grain": "DAILY" } },
        { "term":  { "dim_channel": "ALL" } },
        { "term":  { "dim_customer_segment": "ALL" } },
        { "range": { "stat_date": { "gte": "2026-09-16", "lte": "2026-09-22" } } }
      ]
    }
  },
  "aggs": {
    "total_num": { "sum": { "field": "numerator" } },
    "total_den": { "sum": { "field": "denominator" } },
    "ratio_7d": {
      "bucket_script": {
        "buckets_path": { "n": "total_num", "d": "total_den" },
        "script": "params.d > 0 ? params.n / params.d * 100 : null"
      }
    },
    "by_day": {
      "terms": { "field": "stat_date", "size": 400, "order": { "_key": "asc" } },
      "aggs": {
        "n": { "sum": { "field": "numerator" } },
        "d": { "sum": { "field": "denominator" } },
        "ratio": {
          "bucket_script": {
            "buckets_path": { "n": "n", "d": "d" },
            "script": "params.d > 0 ? params.n / params.d * 100 : null"
          }
        }
      }
    }
  }
}
```

`stat_date` 是 keyword，`terms` 直接返回 `"2026-09-22"` 这种字符串，**不需要 `format` 参数**（见字段对照表 4.4）。

### 5.2 找"哪个渠道在拖后腿"（维度下钻，按值升序）

```jsonc
POST metric_fact/_search
{
  "size": 0,
  "query": {
    "bool": {
      "filter": [
        { "term":  { "project_code": "MTN-Uganda" } },
        { "term":  { "metric_code": "reg_success_rate" } },
        { "term":  { "stat_date": "2026-09-22" } },
        { "term":  { "dim_customer_segment": "ALL" } },
        { "bool": { "must_not": { "term": { "dim_channel": "ALL" } } } }
      ]
    }
  },
  "aggs": {
    "by_channel": {
      "terms": { "field": "dim_channel", "size": 50, "order": { "worst": "asc" } },
      "aggs": { "worst": { "min": { "field": "value_num" } } }
    }
  }
}
```

### 5.3 状态型指标的最新状态

`value_type=STATE` 的指标没有数，只有枚举值，取"最新一条"：

```jsonc
POST metric_fact/_search
{
  "size": 0,
  "query": {
    "bool": {
      "filter": [
        { "term": { "project_code": "MTN-Uganda" } },
        { "term": { "metric_code": "momo_channel_status" } }
      ]
    }
  },
  "aggs": {
    "latest": {
      "top_hits": {
        "size": 1,
        "sort": [ { "stat_time": { "order": "desc" } } ],
        "_source": ["stat_date", "stat_time", "value_code", "etl_time", "calc_version"]
      }
    }
  }
}
```

### 5.4 按领域批量取指标卡片（报表首页）

```jsonc
POST metric_fact/_search
{
  "size": 0,
  "query": {
    "bool": {
      "filter": [
        { "terms": { "project_code": ["MTN-Uganda", "MTN-Ghana"] } },
        { "term":  { "stat_date": "2026-09-22" } },
        { "term":  { "dim_channel": "ALL" } },
        { "term":  { "dim_customer_segment": "ALL" } }
      ]
    }
  },
  "aggs": {
    "by_project": {
      "terms": { "field": "project_code", "size": 10 },
      "aggs": {
        "by_domain": {
          "terms": { "field": "domain_code", "size": 20 },
          "aggs": { "by_metric": { "terms": { "field": "metric_code", "size": 200 } } }
        }
      }
    }
  }
}
```

## 六、风险与运维要点

| 风险 | 说明 | 对策 |
|---|---|---|
| **与日志共集群** | 现有 ES 已承载日志与 `doc_vector`（1024 维 dense_vector + HNSW，吃 page cache）。指标索引被挤到磁盘水位线时，`flood stage`（默认 95%）会让索引**变只读**，复制任务开始报错 | 给指标索引单独配 ILM/水位告警；或独立集群。**只读后不会自动恢复写入**，需要人工解 `index.blocks.read_only_allow_delete` |
| 索引数量增长 | 每天最多 3 个新索引 | 按需删除超期日索引（保留天数由报表回溯需求定，建议 ≥ 400 天以便"去年同日"对比） |
| 副本 | 单节点时 `auto_expand_replicas: 0-1` 自动降到 0 副本 | 单节点即**无冗余**，重建是唯一的恢复手段——这更说明本层必须可从 MySQL 重放 |
| ILM 未配置 | 本模板**不含** ILM，删除策略故意留人工/任务控制 | 不要盲目上 rollover：rolling 出 `-000001` 这类索引会打乱 `{yyyyMMdd}` 命名与"按天重建"的对应关系 |
| `strict_date_optional_time` 报错 | 写入格式不对会直接失败 | 这是防呆设计，不是 bug；失败会在复制任务里带批次号记录，不要改成 `ignore_malformed` |

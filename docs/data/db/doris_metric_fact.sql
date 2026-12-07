-- ============================================================
-- Doris 侧：指标取值契约表（大数据团队写，data-platform 只读）
-- 库建议 ads；表 metric_fact / metric_etl_batch
--
-- 配套：docs/data/db/md_data.sql（平台侧 MySQL，存指标字典）
-- 关联键：metric_code 字符串（MySQL 与 Doris 无法 JOIN，不跨库 JOIN）
--
-- 写入方 = 大数据团队（ETL/Spark/Flink），读取方 = data-platform。
-- 本文件是双方契约，任何字段/维度变更都要走变更流程后同步改这里。
--
-- ===== review 重点 =====
-- [1] 维度列放在 UNIQUE KEY 里，不用 dim_hash。代价：Doris 不支持改 key 列，
--     所以"新增维度"= 建新表 + INSERT OVERWRITE 全分区（迁移贵，但看得见）。
--     备选：dim_hash 进 key、维度列作 value 列（可设 DEFAULT 'ALL'），加维度只需
--     ADD COLUMN；但要求 ETL 保证 hash 与维度列严格一致，一旦不一致就是静默重复行、
--     7 日均直接算错。当前选前者：宁可迁移贵，不要静默错数。
-- [2] 维度列不能设 DEFAULT —— Doris 不允许给 key 列设默认值，所以 ETL 必须显式写 'ALL'。
--     'ALL' = "该指标在这个维度上未下钻"；"不支持该维度"表现为不声明在 metric_dim_scope 里。
--     两者必须能区分，混用 NULL 会让"全量"和"缺数据"看起来一样。
-- [3] 一次物化哪几个维度？下面只给了 channel / customer_segment 两个示例，需双方确认。
--     明细下钻（渠道×机型×地区）不要进这张表，留在数仓 DWS 层。
-- [4] 重算语义推荐"分区级 INSERT OVERWRITE"（见文末），需确认"一天一个统一任务"；
--     若多个任务各写不同指标到同一天分区，覆盖会互相冲掉，那就必须改增量 upsert + 显式删除。
-- ============================================================

-- 指标取值事实表：一行 = 指标 × 粒度 × 时点 × 维度组合
CREATE TABLE IF NOT EXISTS ads.metric_fact (
    `stat_date`            DATE           NOT NULL COMMENT '业务日期；分区列（必须在 key 中）',
    `project_code`         VARCHAR(32)    NOT NULL COMMENT '站点：MTN-Uganda / MTN-Ghana',
    `metric_code`          VARCHAR(64)    NOT NULL COMMENT '指标编码，与 md-data-platform.metric_def.metric_code 一致',
    `grain`                VARCHAR(16)    NOT NULL COMMENT '粒度：REALTIME/HOURLY/DAILY',
    `stat_time`            DATETIME       NOT NULL COMMENT '数据时点：日级=00:00:00，小时级=整点，实时=采集时刻',
    `dim_channel`          VARCHAR(32)    NOT NULL COMMENT '进件渠道；ALL=未下钻（key 列不能设默认值，必须显式写）',
    `dim_customer_segment` VARCHAR(32)    NOT NULL COMMENT '客群分层；ALL=未下钻',

    `value_num`            DECIMAL(24, 6) NULL COMMENT '数值/比率/统计值（value_type=NUMBER）',
    `value_code`           VARCHAR(64)    NULL COMMENT '状态枚举值（value_type=STATE）',
    `numerator`            DECIMAL(24, 6) NULL COMMENT '比率型分子（agg_type=RATIO 时必填）',
    `denominator`          DECIMAL(24, 6) NULL COMMENT '比率型分母（agg_type=RATIO 时必填）',
    `etl_batch_id`         VARCHAR(64)    NULL COMMENT '对应 metric_etl_batch.batch_id，排查/重跑用',
    `calc_version`         VARCHAR(32)    NULL COMMENT '口径版本；改口径重算必须 bump，否则新旧口径会被混在一起算',
    `etl_time`             DATETIME       NULL COMMENT '写入时刻（与 stat_time 区分：补数时两者相差很远）',

    INDEX idx_dim_channel (`dim_channel`) USING INVERTED,
    INDEX idx_dim_customer_segment (`dim_customer_segment`) USING INVERTED,
    -- 增量同步的命脉：本地同步任务①每隔几分钟执行
    --   SELECT ... WHERE stat_date >= {今天-90} AND etl_time >= {本地水位}
    -- 没有这个索引，每次增量拉取都会退化成 90 个分区的全列扫描。
    -- 待确认：Doris 版本是否支持对 DATETIME 列建 INVERTED INDEX（2.0+ 支持）。
    -- 若目标版本不支持，则改为"按分区裁剪 + 只回看最近 N 天"，并在契约文档里写明。
    INDEX idx_etl_time (`etl_time`) USING INVERTED
)
UNIQUE KEY(`stat_date`, `project_code`, `metric_code`, `grain`, `stat_time`, `dim_channel`, `dim_customer_segment`)
PARTITION BY RANGE(`stat_date`) ()
DISTRIBUTED BY HASH(`project_code`, `metric_code`) BUCKETS 32
PROPERTIES (
    "replication_num" = "3",
    "dynamic_partition.enable" = "true",
    "dynamic_partition.time_unit" = "DAY",
    "dynamic_partition.start" = "-1095",
    "dynamic_partition.end" = "3",
    "dynamic_partition.prefix" = "p"
);

-- 批次到齐状态：告警/报表评估前必须先查它。
-- 动机：08:00 评估告警时，只要上游晚了或跑了一半，我们就会基于残缺数据误报或静默漏报，
-- 而且值本身"看起来是合法的"，最难查。status != SUCCESS 或 loaded < expected 时，
-- 应当"跳过该指标组告警 + 发运维通知"，而不是按缺失值告警。
CREATE TABLE IF NOT EXISTS ads.metric_etl_batch (
    `stat_date`           DATE         NOT NULL COMMENT '业务日期；分区列',
    `project_code`        VARCHAR(32)  NOT NULL COMMENT '站点',
    `grain`               VARCHAR(16)  NOT NULL COMMENT '粒度',
    `batch_id`            VARCHAR(64)  NOT NULL COMMENT '本批唯一标识',
    `status`              VARCHAR(16)  NOT NULL COMMENT 'RUNNING/SUCCESS/FAILED/PARTIAL',
    `expected_metric_cnt` INT          NULL COMMENT '本批应有指标数',
    `loaded_metric_cnt`   INT          NULL COMMENT '实际写入指标数',
    `calc_version`        VARCHAR(32)  NULL COMMENT '口径版本',
    `sla_deadline`        DATETIME     NULL COMMENT '约定到齐时间',
    `started_at`          DATETIME     NULL,
    `finished_at`         DATETIME     NULL,
    `error_msg`           VARCHAR(512) NULL
)
UNIQUE KEY(`stat_date`, `project_code`, `grain`, `batch_id`)
PARTITION BY RANGE(`stat_date`) ()
DISTRIBUTED BY HASH(`batch_id`) BUCKETS 4
PROPERTIES (
    "replication_num" = "3",
    "dynamic_partition.enable" = "true",
    "dynamic_partition.time_unit" = "DAY",
    "dynamic_partition.start" = "-1095",
    "dynamic_partition.end" = "3",
    "dynamic_partition.prefix" = "p"
);

-- ============================================================
-- 写入约定
-- ============================================================

-- 1) 落数：维度未下钻的行，维度列显式写 'ALL'
--    INSERT INTO ads.metric_fact
--      (stat_date, project_code, metric_code, grain, stat_time,
--       dim_channel, dim_customer_segment,
--       value_num, value_code, numerator, denominator, etl_batch_id, calc_version, etl_time)
--    VALUES ('2026-09-22','MTN-Uganda','reg_success_rate','DAILY','2026-09-22 00:00:00',
--            'ALL','ALL', 98.5, NULL, 3152, 3200, '20260922_ug_daily_01','v3', NOW());

-- 2) 重算某天：整分区覆盖，天然不留脏行（推荐）
--    INSERT OVERWRITE TABLE ads.metric_fact PARTITION(p20260922)
--    SELECT ... ;
--    -- 注意：同一分区若由多个任务分别覆盖，会互相冲掉 —— 需保证"一天一个统一任务"。

-- 3) 到齐后登记状态
--    INSERT INTO ads.metric_etl_batch
--      (stat_date, project_code, grain, batch_id, status, expected_metric_cnt,
--       loaded_metric_cnt, calc_version, sla_deadline, started_at, finished_at)
--    VALUES ('2026-09-22','MTN-Uganda','DAILY','20260922_ug_daily_01','SUCCESS',49,49,'v3',
--            '2026-09-22 07:30:00', NOW(), NOW());

-- ============================================================
-- 典型查询（data-platform 侧）
-- ============================================================

-- 4) 站点级当值（告警主路径）：固定取未下钻行
--    SELECT stat_time, value_num, value_code, numerator, denominator
--    FROM ads.metric_fact
--    WHERE project_code = 'MTN-Uganda' AND metric_code = 'reg_success_rate'
--      AND grain = 'DAILY' AND stat_time = '2026-09-22 00:00:00'
--      AND dim_channel = 'ALL' AND dim_customer_segment = 'ALL';

-- 5) 7 日均。比率型必须用分子分母重算 —— avg(比率) != sum(分子)/sum(分母)，
--    直接对 value_num 求平均在跨维度/跨时间汇总时是错的：
--    SELECT stat_date,
--           SUM(numerator) / NULLIF(SUM(denominator), 0) * 100 AS ratio_7d
--    FROM ads.metric_fact
--    WHERE project_code = 'MTN-Uganda' AND metric_code = 'reg_success_rate'
--      AND grain = 'DAILY' AND dim_channel = 'ALL' AND dim_customer_segment = 'ALL'
--      AND stat_date BETWEEN DATE_SUB('2026-09-22', 6) AND '2026-09-22'
--    GROUP BY stat_date;
--    -- 简单 7 日均（仅流量型/均值型可用）：
--    -- AVG(value_num) OVER (ORDER BY stat_date ROWS BETWEEN 6 PRECEDING AND CURRENT ROW)

-- 6) 维度下钻：同一时点，维度组合 != 'ALL'
--    SELECT dim_channel, value_num, numerator, denominator
--    FROM ads.metric_fact
--    WHERE project_code = 'MTN-Uganda' AND metric_code = 'reg_success_rate'
--      AND grain = 'DAILY' AND stat_time = '2026-09-22 00:00:00'
--      AND dim_channel <> 'ALL' AND dim_customer_segment = 'ALL'
--    ORDER BY dim_channel;

-- 7) 漏写巡检（每日跑）：声明的指标数与实际写入数是否一致
--    SELECT b.project_code, b.stat_date, b.expected_metric_cnt, b.loaded_metric_cnt,
--           COUNT(DISTINCT f.metric_code) AS actual_cnt
--    FROM ads.metric_etl_batch b
--    LEFT JOIN ads.metric_fact f
--      ON f.stat_date = b.stat_date AND f.project_code = b.project_code AND f.grain = b.grain
--    WHERE b.stat_date = '2026-09-22'
--    GROUP BY b.project_code, b.stat_date, b.expected_metric_cnt, b.loaded_metric_cnt;

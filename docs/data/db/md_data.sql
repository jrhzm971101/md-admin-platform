-- ------------------------------------------------------------
-- data-platform 业务库 DDL（指标字典 / 平台侧元数据）
-- 库名建议 md-data-platform；utf8mb4
-- 可重复执行：建表用 IF NOT EXISTS，种子用 INSERT ... ON DUPLICATE KEY UPDATE（撞主键降级成空更新，
--   不覆盖库里已改过的行），因此本文件在既有库上重跑既不会报错、也不会把数据刷回去。
--   唯一需要手工做的是「给既有表加列」，见文末「附：既有库增量升级」。
-- 数据来源：md-data-hub 前端 mock 种子 src/api/mock/dataset.ts 的 INDICATOR_SEED（57 条指标）
-- 边界（三层，字段级对照见 docs/data/db/metric_fact_field_mapping.md）：
--   契约层 各区域 Doris ads.metric_fact / metric_etl_batch
--           大数据团队写，本平台只读；见 docs/data/db/doris_metric_fact.sql
--   权威层 本库 metric_fact（第 3 节）
--           同步任务①从契约层拉取；【告警引擎唯一读取源】= source of truth
--   派生层 本地 ES metric_fact_*
--           复制任务②从本库增量复制；只服务报表/探索/AI 归因
--   两条铁律：告警不读 ES（否则 ES 变成关键路径）；派生值只在 MySQL 生成、单向复制，
--             绝不回写 Doris（否则等于两套口径）。
--   本库其余表（metric_def / metric_tag / metric_dim_def / metric_dim_scope / metric_state_enum）
--   是"平台自己的元数据"，只在 MySQL 存在，不进 Doris、不进 ES。
-- 跨库关联只用 metric_code 字符串（MySQL 与 Doris 无法 JOIN，不跨库 JOIN）。
--
-- ===== review 重点（都是我无法替你决定的口径问题）=====
-- [1] metric_code 目前取"数仓 ETL 脚本文件名去扩展名"（如 reg_success_rate），
--     好处是与大数据团队现有命名一致、无需另造一套。若希望带领域前缀
--     （funnel_reg_success_rate），必须在冻结前定 —— 冻结后再改要同时动大数据团队和历史数据。
-- [2] agg_type 是我按规则推的：unit 为 %/‰ → RATIO，状态型 → LAST，其余按流量型 SUM。
--     但"快照型 vs 流量型"是语义判断（在贷余额求和没意义、交易总额该求和），
--     我有 8 行是人工指定的，已在文中用 REVIEW 标出，请复核。
-- [3] numerator_desc / denominator_desc 只填了 desc 里明确写「口径：A / B」的 5 行。
--     其余比率型留空 —— 比率型必须能拆出分子分母，否则 7 日均和跨维度汇总都会算错。
--     待补清单：SELECT * FROM metric_def WHERE agg_type='RATIO' AND numerator_desc IS NULL;
-- [4] domain_code 全部留空。mock 里的领域是用正则匹配指标名猜的（dataset.ts 的 classify()），
--     直接跑出来 19 条落进 funnel（交易总额、在贷余额、日活用户数都在里面），明显不对；
--     现有 tags 也不足以推导（"状态"标签横跨 data/risk/payment/service）。
--     参考：tags → 领域的建议映射见文件末尾，请确认后我回填。
-- [5] metric_dim_scope 故意不灌数据，理由同 [4]，参考映射见该表注释。
-- [6] 本文件只建"字典"，不含告警规则/事件表（那些是平台运行数据，另出 DDL）。
-- ------------------------------------------------------------

-- 指标字典：编码 / 口径 / 值形态 / 聚合语义 / 来源宽表
CREATE TABLE IF NOT EXISTS metric_def (
    id               BIGINT       NOT NULL AUTO_INCREMENT COMMENT '主键',
    project_code     VARCHAR(32)  NOT NULL COMMENT '站点/项目：MTN-Uganda / MTN-Ghana',
    metric_code      VARCHAR(64)  NOT NULL COMMENT '指标编码，跨团队契约键；规则/告警只引用它，不引用中文名',
    metric_name      VARCHAR(128) NOT NULL COMMENT '中文名，可改，仅展示',
    metric_desc      VARCHAR(512) DEFAULT NULL COMMENT '口径说明',
    indicator_kind   VARCHAR(16)  NOT NULL DEFAULT 'NUMERIC' COMMENT '页面「类型」分类：NUMERIC/STATE/STATISTICAL。与 value_type 是两个维度 —— STATISTICAL（交易总额这类规模量）的值形态依然是 NUMBER',
    domain_code      VARCHAR(16)  DEFAULT NULL COMMENT '领域：funnel/payment/risk/model/service/data；待业务确认，见文件头 [4]',
    value_type       VARCHAR(16)  NOT NULL COMMENT '值形态：NUMBER=数值 STATE=状态枚举（只描述"值长什么样"）',
    agg_type         VARCHAR(16)  NOT NULL COMMENT '聚合语义：SUM/COUNT/RATIO/AVG/LAST/MAX（只描述"怎么 roll-up"）',
    grain            VARCHAR(16)  NOT NULL COMMENT '粒度：REALTIME/HOURLY/DAILY',
    freq_text        VARCHAR(32)  DEFAULT NULL COMMENT '调度频率文案；到齐 SLA 由 Doris metric_etl_batch.sla_deadline 承载',
    unit             VARCHAR(16)  DEFAULT NULL COMMENT '单位：%/‰/元/笔/人/ms/次/条；状态型为 NULL',
    scale            TINYINT      NOT NULL DEFAULT 2 COMMENT '落库/展示小数位',
    numerator_desc   VARCHAR(128) DEFAULT NULL COMMENT '比率型分子口径（agg_type=RATIO 时必填）',
    denominator_desc VARCHAR(128) DEFAULT NULL COMMENT '比率型分母口径（agg_type=RATIO 时必填）',
    src_table        VARCHAR(128) DEFAULT NULL COMMENT '数仓宽表/视图名',
    src_sql_path     VARCHAR(255) DEFAULT NULL COMMENT '口径 SQL 在数仓仓库的路径',
    sql_text         TEXT         DEFAULT NULL COMMENT '口径 SQL 正文（详情抽屉整段展示）。只读字段：由大数据团队回填，平台不生成也不改写',
    owner_code       VARCHAR(32)  DEFAULT NULL COMMENT '归口团队',
    visibility       VARCHAR(16)  NOT NULL DEFAULT 'DRAFT' COMMENT 'PUBLISHED/DRAFT，只有 PUBLISHED 可被规则引用',
    status           VARCHAR(16)  NOT NULL DEFAULT 'ONLINE' COMMENT 'ONLINE/OFFLINE/PAUSED',
    created_at       DATETIME     NOT NULL DEFAULT CURRENT_TIMESTAMP,
    updated_at       DATETIME     NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
    PRIMARY KEY (id),
    UNIQUE KEY uk_metric (project_code, metric_code),
    KEY idx_domain (project_code, domain_code),
    KEY idx_visibility (project_code, visibility, status)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='指标字典（平台侧元数据）';

-- 初始数据：57 条。转换规则：
--   metric_code      = src_sql_path 的文件名（去 .sql）
--   value_type       = 原 NUMERIC/STATISTICAL 归一为 NUMBER，STATE 保留
--   baseValue        = 故意不带进来，当前值从 Doris 取（原 mock 把当前值塞在字典里，落库要拆开）
--   freq             = 落到 freq_text（"每日08:00"/"每小时"/"实时"/"T+1 日终" 是展示文案，不是机器格式）
--   visibility       = 全部 PUBLISHED（mock 种子即已发布）
INSERT INTO metric_def (id, project_code, metric_code, metric_name, metric_desc, value_type,
                        agg_type, grain, freq_text, unit, scale, numerator_desc, denominator_desc,
                        src_table, src_sql_path, owner_code, visibility, status) VALUES
(1, 'MTN-Uganda', 'reg_success_rate', '新客opt-in注册成功率', '新客 opt-in 注册成功率(%)，口径：注册成功数 / 发起注册数', 'NUMBER', 'RATIO', 'DAILY', '每日08:00', '%', 2, '注册成功数', '发起注册数', 'mfs_lending_api_v101_vw', 'etl/ug/reg_success_rate.sql', '运营', 'PUBLISHED', 'ONLINE'),
(2, 'MTN-Uganda', 'credit_pass_rate', '新客授信通过率', '新客授信审批通过率(%)，口径：风控 PASS 数 / 总申请数', 'NUMBER', 'RATIO', 'DAILY', '每日08:00', '%', 2, '风控 PASS 数', '总申请数', 'credit_decision_vw', 'etl/ug/credit_pass_rate.sql', '风控', 'PUBLISHED', 'ONLINE'),
-- [3] 首贷申请转化率 -> REVIEW 比率型缺分子/分母口径
(3, 'MTN-Uganda', 'first_loan_rate', '首贷申请转化率', '首次申请贷款用户 / 新注册用户(%)', 'NUMBER', 'RATIO', 'DAILY', '每日08:00', '%', 2, NULL, NULL, 'first_loan_funnel_vw', 'etl/ug/first_loan_rate.sql', '运营', 'PUBLISHED', 'ONLINE'),
-- [4] 复贷率 -> REVIEW 比率型缺分子/分母口径
(4, 'MTN-Uganda', 'repeat_rate', '复贷率', '30 天内再次借款用户占比(%)', 'NUMBER', 'RATIO', 'DAILY', '每日08:00', '%', 2, NULL, NULL, 'repeat_loan_vw', 'etl/ug/repeat_rate.sql', '运营', 'PUBLISHED', 'ONLINE'),
-- [5] 额度使用率 -> REVIEW 比率型缺分子/分母口径
(5, 'MTN-Uganda', 'credit_util', '额度使用率', '已用额度 / 总授信额度(%)', 'NUMBER', 'RATIO', 'DAILY', '每日08:00', '%', 2, NULL, NULL, 'credit_utilization_vw', 'etl/ug/credit_util.sql', '风控', 'PUBLISHED', 'ONLINE'),
-- [6] 银行卡绑定成功率 -> REVIEW 比率型缺分子/分母口径
(6, 'MTN-Uganda', 'bind_card_rate', '银行卡绑定成功率', '用户绑卡成功率(%)', 'NUMBER', 'RATIO', 'HOURLY', '每小时', '%', 2, NULL, NULL, 'bank_card_bind_vw', 'etl/ug/bind_card_rate.sql', '运营', 'PUBLISHED', 'ONLINE'),
(7, 'MTN-Uganda', 'repay_rate', '还款成功率', '用户还款成功率(%)，口径：还款成功笔数 / 发起还款笔数', 'NUMBER', 'RATIO', 'DAILY', '每日08:00', '%', 2, '还款成功笔数', '发起还款笔数', 'repayment_vw', 'etl/ug/repay_rate.sql', '运营', 'PUBLISHED', 'ONLINE'),
(8, 'MTN-Uganda', 'disburse_rate', '放款成功率', '放款请求成功率(%)，口径：放款成功笔数 / 发起放款笔数', 'NUMBER', 'RATIO', 'DAILY', '每日08:00', '%', 2, '放款成功笔数', '发起放款笔数', 'disbursement_vw', 'etl/ug/disburse_rate.sql', '运营', 'PUBLISHED', 'ONLINE'),
-- [9] MoMo放款到账成功率 -> REVIEW 比率型缺分子/分母口径
(9, 'MTN-Uganda', 'momo_disburse_rate', 'MoMo放款到账成功率', '放款到达 MoMo 钱包的成功率(%)', 'NUMBER', 'RATIO', 'HOURLY', '每小时', '%', 2, NULL, NULL, 'momo_disburse_vw', 'etl/ug/momo_disburse_rate.sql', '运维', 'PUBLISHED', 'ONLINE'),
-- [10] MoMo交易成功率 -> REVIEW 比率型缺分子/分母口径
(10, 'MTN-Uganda', 'momo_txn_rate', 'MoMo交易成功率', 'MoMo 支付交易成功率(%)', 'NUMBER', 'RATIO', 'HOURLY', '每小时', '%', 2, NULL, NULL, 'momo_transaction_vw', 'etl/ug/momo_txn_rate.sql', '运营', 'PUBLISHED', 'ONLINE'),
(11, 'MTN-Uganda', 'txn_total', '交易总额', '每日交易总金额(元)', 'NUMBER', 'SUM', 'DAILY', '每日08:00', '元', 0, NULL, NULL, 'transaction_summary_vw', 'etl/ug/txn_total.sql', '运营', 'PUBLISHED', 'ONLINE'),
(12, 'MTN-Uganda', 'txn_count', '交易笔数', '每日成功交易总笔数', 'NUMBER', 'SUM', 'DAILY', '每日08:00', '笔', 0, NULL, NULL, 'transaction_summary_vw', 'etl/ug/txn_count.sql', '运营', 'PUBLISHED', 'ONLINE'),
-- [13] 逾期率DPD7+ -> REVIEW 比率型缺分子/分母口径
(13, 'MTN-Uganda', 'dpd7_rate', '逾期率DPD7+', '逾期 7 天以上贷款余额占比(%)', 'NUMBER', 'RATIO', 'DAILY', '每日08:00', '%', 2, NULL, NULL, 'overdue_dpd_vw', 'etl/ug/dpd7_rate.sql', '风控', 'PUBLISHED', 'ONLINE'),
-- [14] 逾期率DPD30+ -> REVIEW 比率型缺分子/分母口径
(14, 'MTN-Uganda', 'dpd30_rate', '逾期率DPD30+', '逾期 30 天以上贷款余额占比(%)', 'NUMBER', 'RATIO', 'DAILY', '每日08:00', '%', 2, NULL, NULL, 'overdue_dpd_vw', 'etl/ug/dpd30_rate.sql', '风控', 'PUBLISHED', 'ONLINE'),
-- [15] 逾期率DPD90+ -> REVIEW 比率型缺分子/分母口径
(15, 'MTN-Uganda', 'dpd90_rate', '逾期率DPD90+', '逾期 90 天以上贷款余额占比(%)，严重坏账红线', 'NUMBER', 'RATIO', 'DAILY', '每日08:00', '%', 2, NULL, NULL, 'overdue_dpd_vw', 'etl/ug/dpd90_rate.sql', '风控', 'PUBLISHED', 'ONLINE'),
-- [16] 催收回收率 -> REVIEW 比率型缺分子/分母口径
(16, 'MTN-Uganda', 'collection_rate', '催收回收率', '逾期后成功回收金额 / 逾期总金额(%)', 'NUMBER', 'RATIO', 'DAILY', '每日08:00', '%', 2, NULL, NULL, 'collection_recovery_vw', 'etl/ug/collection_rate.sql', '风控', 'PUBLISHED', 'ONLINE'),
-- [17] 在贷余额 -> REVIEW agg_type=快照/均值型，请复核
(17, 'MTN-Uganda', 'loan_balance', '在贷余额', '当前所有未结清贷款余额总和(元)', 'NUMBER', 'LAST', 'DAILY', 'T+1 日终', '元', 0, NULL, NULL, 'loan_balance_vw', 'etl/ug/loan_balance.sql', '风控', 'PUBLISHED', 'ONLINE'),
(18, 'MTN-Uganda', 't0_disburse_amt', 'T+0放款金额', '当日放款总金额(元)', 'NUMBER', 'SUM', 'HOURLY', '每小时', '元', 0, NULL, NULL, 'disbursement_vw', 'etl/ug/t0_disburse_amt.sql', '运营', 'PUBLISHED', 'ONLINE'),
(19, 'MTN-Uganda', 't0_disburse_cnt', 'T+0放款笔数', '当日放款总笔数', 'NUMBER', 'SUM', 'HOURLY', '每小时', '笔', 0, NULL, NULL, 'disbursement_vw', 'etl/ug/t0_disburse_cnt.sql', '运营', 'PUBLISHED', 'ONLINE'),
-- [20] 资金沉淀余额 -> REVIEW agg_type=快照/均值型，请复核
(20, 'MTN-Uganda', 'wallet_balance', '资金沉淀余额', '用户钱包余额总和(元)', 'NUMBER', 'LAST', 'DAILY', 'T+1 日终', '元', 0, NULL, NULL, 'wallet_balance_vw', 'etl/ug/wallet_balance.sql', '风控', 'PUBLISHED', 'ONLINE'),
-- [21] 日活用户数 -> REVIEW agg_type=快照/均值型，请复核
(21, 'MTN-Uganda', 'dau', '日活用户数', '每日活跃用户数', 'NUMBER', 'AVG', 'DAILY', '每日08:00', '人', 0, NULL, NULL, 'user_behavior_daily_vw', 'etl/ug/dau.sql', '运营', 'PUBLISHED', 'ONLINE'),
(22, 'MTN-Uganda', 'new_users', '新增注册用户数', '每日新增注册用户数', 'NUMBER', 'SUM', 'DAILY', '每日08:00', '人', 0, NULL, NULL, 'user_register_daily_vw', 'etl/ug/new_users.sql', '运营', 'PUBLISHED', 'ONLINE'),
-- [23] 客诉率 -> REVIEW 比率型缺分子/分母口径
(23, 'MTN-Uganda', 'complaint_rate', '客诉率', '客诉工单数 / 总交易笔数(‰)', 'NUMBER', 'RATIO', 'DAILY', '每日08:00', '‰', 2, NULL, NULL, 'customer_complaint_vw', 'etl/ug/complaint_rate.sql', '运营', 'PUBLISHED', 'ONLINE'),
-- [24] 客户触达成功率 -> REVIEW 比率型缺分子/分母口径
(24, 'MTN-Uganda', 'reach_rate', '客户触达成功率', '短信 / USSD 推送触达成功率(%)', 'NUMBER', 'RATIO', 'DAILY', '每日08:00', '%', 2, NULL, NULL, 'customer_reach_vw', 'etl/ug/reach_rate.sql', '运营', 'PUBLISHED', 'ONLINE'),
(25, 'MTN-Uganda', 'sms_daily', '短信日发送量', 'Digiops 每日短信发送总量', 'NUMBER', 'SUM', 'DAILY', '每日08:00', '条', 0, NULL, NULL, 'sms_daily_stats_vw', 'etl/ug/sms_daily.sql', '运营', 'PUBLISHED', 'ONLINE'),
(26, 'MTN-Uganda', 'bill_status', '账单状态', '账单当前状态: ACTIVE / PAIDOFF / OVERDUE / CANCELLED', 'STATE', 'LAST', 'REALTIME', '实时', NULL, 4, NULL, NULL, 'bill_info_vw', 'etl/ug/bill_status.sql', '风控', 'PUBLISHED', 'ONLINE'),
(27, 'MTN-Uganda', 'momo_channel', 'MoMo通道状态', 'MoMo 支付通道状态: NORMAL / DEGRADED / DOWN', 'STATE', 'LAST', 'REALTIME', '实时', NULL, 4, NULL, NULL, 'momo_channel_vw', 'etl/ug/momo_channel.sql', '运维', 'PUBLISHED', 'ONLINE'),
(28, 'MTN-Uganda', 'pay_channel_status', '支付通道状态', '支付通道连接: NORMAL / DEGRADED / DOWN / MAINTENANCE', 'STATE', 'LAST', 'HOURLY', '每小时', NULL, 4, NULL, NULL, 'payment_channel_vw', 'etl/ug/pay_channel_status.sql', '运维', 'PUBLISHED', 'ONLINE'),
(29, 'MTN-Uganda', 'risk_decision', '风控决策结果', '风控决策: PASS / REJECT / REVIEW / MANUAL', 'STATE', 'LAST', 'REALTIME', '实时', NULL, 4, NULL, NULL, 'credit_decision_vw', 'etl/ug/risk_decision.sql', '风控', 'PUBLISHED', 'ONLINE'),
(30, 'MTN-Uganda', 'data_collect_status', '数据源采集状态', '数据采集状态: COMPLETE / PARTIAL / MISSING / TIMEOUT', 'STATE', 'LAST', 'DAILY', '每日08:00', NULL, 4, NULL, NULL, 'data_collection_vw', 'etl/ug/data_collect_status.sql', '数据', 'PUBLISHED', 'ONLINE'),
(31, 'MTN-Uganda', 'data_sync', '数据同步链路状态', 'EVA 库 → 业务数仓同步状态: NORMAL / DELAYED / BROKEN', 'STATE', 'LAST', 'HOURLY', '每小时', NULL, 4, NULL, NULL, 'data_sync_status_vw', 'etl/ug/data_sync.sql', '数据', 'PUBLISHED', 'ONLINE'),
(32, 'MTN-Uganda', 'flink_label_status', '标签计算任务状态', 'Flink 标签计算任务状态: RUNNING / FAILED / STOPPED / UNKNOWN', 'STATE', 'LAST', 'HOURLY', '每小时', NULL, 4, NULL, NULL, 'flink_job_status_vw', 'etl/ug/flink_label_status.sql', '数据', 'PUBLISHED', 'ONLINE'),
(33, 'MTN-Uganda', 'doris_be', 'BE节点状态', 'Doris BE 节点健康状态: ONLINE / OFFLINE / CRASHED', 'STATE', 'LAST', 'REALTIME', '实时', NULL, 4, NULL, NULL, 'doris_be_status_vw', 'etl/ug/doris_be.sql', '研发', 'PUBLISHED', 'ONLINE'),
(34, 'MTN-Uganda', 'list_sync', '名单数据同步状态', '黑白名单数据同步状态: SYNCED / OUTDATED / FAILED', 'STATE', 'LAST', 'DAILY', '每日08:00', NULL, 4, NULL, NULL, 'list_sync_status_vw', 'etl/ug/list_sync.sql', '风控', 'PUBLISHED', 'ONLINE'),
(35, 'MTN-Uganda', 'limit_dispersion', '额度离散度异常标记', '同批次用户额度分布异常标记: NORMAL / TOO_UNIFORM / TOO_HIGH', 'STATE', 'LAST', 'DAILY', '每日08:00', NULL, 4, NULL, NULL, 'limit_dispersion_vw', 'etl/ug/limit_dispersion.sql', '风控', 'PUBLISHED', 'ONLINE'),
(36, 'MTN-Uganda', 'risk_engine', '风控策略执行状态', '风控策略引擎状态: RUNNING / DEGRADED / STOPPED', 'STATE', 'LAST', 'REALTIME', '实时', NULL, 4, NULL, NULL, 'risk_engine_status_vw', 'etl/ug/risk_engine.sql', '风控', 'PUBLISHED', 'ONLINE'),
-- [37] 黑名单命中率 -> REVIEW 比率型缺分子/分母口径
(37, 'MTN-Uganda', 'blacklist_hit', '黑名单命中率', '申请用户命中黑名单的占比(%)', 'NUMBER', 'RATIO', 'DAILY', '每日08:00', '%', 2, NULL, NULL, 'blacklist_check_vw', 'etl/ug/blacklist_hit.sql', '风控', 'PUBLISHED', 'ONLINE'),
-- [38] 白名单通过率 -> REVIEW 比率型缺分子/分母口径
(38, 'MTN-Uganda', 'whitelist_pass', '白名单通过率', '白名单内用户申请通过的占比(%)', 'NUMBER', 'RATIO', 'DAILY', '每日08:00', '%', 2, NULL, NULL, 'whitelist_check_vw', 'etl/ug/whitelist_pass.sql', '风控', 'PUBLISHED', 'ONLINE'),
(39, 'MTN-Uganda', 'limit_config_rate', '额度配置成功率', '风控额度赋值成功率(%)，口径：额度写入成功数 / 总配置数', 'NUMBER', 'RATIO', 'HOURLY', '每小时', '%', 2, '额度写入成功数', '总配置数', 'credit_limit_config_vw', 'etl/ug/limit_config_rate.sql', '风控', 'PUBLISHED', 'ONLINE'),
(40, 'MTN-Uganda', 'overlimit_cnt', '超额放款笔数', '放款金额超过授信额度的异常笔数', 'NUMBER', 'SUM', 'HOURLY', '每小时', '笔', 0, NULL, NULL, 'overlimit_disburse_vw', 'etl/ug/overlimit_cnt.sql', '风控', 'PUBLISHED', 'ONLINE'),
-- [41] 模型PSI值 -> REVIEW agg_type=快照/均值型，请复核
(41, 'MTN-Uganda', 'model_psi', '模型PSI值', '模型 Population Stability Index，> 0.25 表示分布显著偏移', 'NUMBER', 'AVG', 'DAILY', '每日08:00', NULL, 4, NULL, NULL, 'model_monitor_vw', 'etl/ug/model_psi.sql', '模型', 'PUBLISHED', 'ONLINE'),
-- [42] 模型特征缺失率 -> REVIEW 比率型缺分子/分母口径
(42, 'MTN-Uganda', 'model_feature_null', '模型特征缺失率', '模型入模特征的空值占比(%)', 'NUMBER', 'RATIO', 'DAILY', '每日08:00', '%', 2, NULL, NULL, 'model_monitor_vw', 'etl/ug/model_feature_null.sql', '模型', 'PUBLISHED', 'ONLINE'),
-- [43] 模型推理耗时 -> REVIEW agg_type=快照/均值型，请复核
(43, 'MTN-Uganda', 'model_latency', '模型推理耗时', '风控模型单次推理平均耗时(ms)', 'NUMBER', 'AVG', 'HOURLY', '每小时', 'ms', 0, NULL, NULL, 'model_monitor_vw', 'etl/ug/model_latency.sql', '模型', 'PUBLISHED', 'ONLINE'),
-- [44] 模型A/B分流比例 -> REVIEW agg_type=快照/均值型，请复核
(44, 'MTN-Uganda', 'ab_split', '模型A/B分流比例', '实验组 vs 对照组流量分配偏差(%)', 'NUMBER', 'AVG', 'DAILY', '每日08:00', '%', 2, NULL, NULL, 'ab_test_vw', 'etl/ug/ab_split.sql', '模型', 'PUBLISHED', 'ONLINE'),
-- [45] Redis内存使用率 -> REVIEW 比率型缺分子/分母口径
(45, 'MTN-Uganda', 'redis_mem', 'Redis内存使用率', 'Redis 实例内存使用率(%)', 'NUMBER', 'RATIO', 'REALTIME', '实时', '%', 2, NULL, NULL, 'redis_monitor_vw', 'etl/ug/redis_mem.sql', '研发', 'PUBLISHED', 'ONLINE'),
-- [46] API错误率 -> REVIEW 比率型缺分子/分母口径
(46, 'MTN-Uganda', 'api_error_rate', 'API错误率', '5xx / 4xx 错误响应占比(%)', 'NUMBER', 'RATIO', 'REALTIME', '实时', '%', 2, NULL, NULL, 'api_gateway_log_vw', 'etl/ug/api_error_rate.sql', '研发', 'PUBLISHED', 'ONLINE'),
-- [47] API平均响应时间 -> REVIEW agg_type=快照/均值型，请复核
(47, 'MTN-Uganda', 'api_latency', 'API平均响应时间', 'LMS / risk-open-api 平均响应时间(ms)', 'NUMBER', 'AVG', 'REALTIME', '实时', 'ms', 0, NULL, NULL, 'api_gateway_log_vw', 'etl/ug/api_latency.sql', '研发', 'PUBLISHED', 'ONLINE'),
(48, 'MTN-Uganda', 'k8s_restart', 'K8s Pod重启次数', '生产环境 Pod 异常重启累计次数', 'NUMBER', 'SUM', 'HOURLY', '每小时', '次', 0, NULL, NULL, 'k8s_pod_status_vw', 'etl/ug/k8s_restart.sql', '研发', 'PUBLISHED', 'ONLINE'),
-- [49] 数据库连接池使用率 -> REVIEW 比率型缺分子/分母口径
(49, 'MTN-Uganda', 'db_pool', '数据库连接池使用率', 'DB 连接池使用占比(%)', 'NUMBER', 'RATIO', 'REALTIME', '实时', '%', 2, NULL, NULL, 'db_pool_vw', 'etl/ug/db_pool.sql', '研发', 'PUBLISHED', 'ONLINE'),
-- [50] 新客opt-in注册成功率 -> REVIEW 比率型缺分子/分母口径
(50, 'MTN-Ghana', 'reg_success_rate', '新客opt-in注册成功率', 'Ghana 新客 opt-in 注册成功率(%)', 'NUMBER', 'RATIO', 'DAILY', '每日08:00', '%', 2, NULL, NULL, 'mfs_lending_api_v101_vw_gh', 'etl/gh/reg_success_rate.sql', '运营', 'PUBLISHED', 'ONLINE'),
-- [51] 新客授信通过率 -> REVIEW 比率型缺分子/分母口径
(51, 'MTN-Ghana', 'credit_pass_rate', '新客授信通过率', 'Ghana 新客授信审批通过率(%)', 'NUMBER', 'RATIO', 'DAILY', '每日08:00', '%', 2, NULL, NULL, 'credit_decision_vw_gh', 'etl/gh/credit_pass_rate.sql', '风控', 'PUBLISHED', 'ONLINE'),
-- [52] 逾期率DPD30+ -> REVIEW 比率型缺分子/分母口径
(52, 'MTN-Ghana', 'dpd30_rate', '逾期率DPD30+', 'Ghana 逾期 30 天以上贷款余额占比(%)', 'NUMBER', 'RATIO', 'DAILY', '每日08:00', '%', 2, NULL, NULL, 'overdue_dpd_vw_gh', 'etl/gh/dpd30_rate.sql', '风控', 'PUBLISHED', 'ONLINE'),
(53, 'MTN-Ghana', 't0_disburse_amt', 'T+0放款金额', 'Ghana 当日放款总金额(元)', 'NUMBER', 'SUM', 'HOURLY', '每小时', '元', 0, NULL, NULL, 'disbursement_vw_gh', 'etl/gh/t0_disburse_amt.sql', '运营', 'PUBLISHED', 'ONLINE'),
-- [54] 还款成功率 -> REVIEW 比率型缺分子/分母口径
(54, 'MTN-Ghana', 'repay_rate', '还款成功率', 'Ghana 用户还款成功率(%)', 'NUMBER', 'RATIO', 'DAILY', '每日08:00', '%', 2, NULL, NULL, 'repayment_vw_gh', 'etl/gh/repay_rate.sql', '运营', 'PUBLISHED', 'ONLINE'),
-- [55] 日活用户数 -> REVIEW agg_type=快照/均值型，请复核
(55, 'MTN-Ghana', 'dau', '日活用户数', 'Ghana 每日活跃用户数', 'NUMBER', 'AVG', 'DAILY', '每日08:00', '人', 0, NULL, NULL, 'user_behavior_daily_vw_gh', 'etl/gh/dau.sql', '运营', 'PUBLISHED', 'ONLINE'),
(56, 'MTN-Ghana', 'momo_channel', 'MoMo通道状态', 'Ghana MoMo 通道状态: NORMAL / DEGRADED / DOWN', 'STATE', 'LAST', 'REALTIME', '实时', NULL, 4, NULL, NULL, 'momo_channel_vw_gh', 'etl/gh/momo_channel.sql', '运维', 'PUBLISHED', 'ONLINE'),
(57, 'MTN-Ghana', 'data_collect_status', '数据源采集状态', 'Ghana 数据采集状态: COMPLETE / PARTIAL / MISSING / TIMEOUT', 'STATE', 'LAST', 'DAILY', '每日08:00', NULL, 4, NULL, NULL, 'data_collection_vw_gh', 'etl/gh/data_collect_status.sql', '数据', 'PUBLISHED', 'ONLINE')
-- 幂等：本段会在既有库上重跑（见文末「既有库增量升级」）。种子行的主键是固定字面量，
-- 撞主键只可能是「这一行已经在库里」，降级成空更新即可；绝不覆盖库里已被改过的行。
ON DUPLICATE KEY UPDATE id = id;

-- 页面「类型」分类回填。mock 种子里 NUMERIC/STATE/STATISTICAL 是**展示分类**，不是值形态：
-- 3 条 STATISTICAL（交易总额 / 交易笔数 / 资金沉淀余额）的值形态都是 NUMBER。
-- 因此 indicator_kind 与 value_type 并存：前者给页面筛选，后者给落库与聚合。
-- 数量核对：NUMERIC 41 / STATE 13 / STATISTICAL 3 = 57，与 mock 种子逐条一致。
UPDATE metric_def SET indicator_kind = 'STATE' WHERE value_type = 'STATE';
UPDATE metric_def SET indicator_kind = 'STATISTICAL'
WHERE project_code = 'MTN-Uganda'
  AND metric_code IN ('txn_total', 'txn_count', 'wallet_balance');

-- 口径 SQL 正文占位。**这不是真实口径**：真 SQL 由大数据团队按 src_sql_path 回填。
-- 只写「待回填」骨架，避免详情抽屉空白到让人误以为字段没接上；
-- 条件是 sql_text IS NULL，所以大数据团队回填后重跑本脚本不会覆盖真内容。
UPDATE metric_def
SET sql_text = CONCAT(
        '-- 【待大数据团队回填】以下为平台生成的占位骨架，不是真实口径 SQL。\n',
        '-- 口径脚本路径: ', IFNULL(src_sql_path, '(未登记)'), '\n',
        '-- 目标宽表    : ', IFNULL(src_table, '(未登记)'), '\n',
        'SELECT\n  dt,\n  <metric_value> AS metric_value\nFROM ', IFNULL(src_table, '<table>'), '\n',
        'WHERE dt = <bizdate_param>\n  AND project_code = <project_code>;'
    )
WHERE sql_text IS NULL;

-- 指标标签（多值，从字典里拆出来，便于按标签检索）
CREATE TABLE IF NOT EXISTS metric_tag (
    metric_id BIGINT      NOT NULL COMMENT 'metric_def.id',
    tag_name  VARCHAR(32) NOT NULL COMMENT '标签名：漏斗/核心/资产质量 ...',
    PRIMARY KEY (metric_id, tag_name)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='指标标签';

INSERT INTO metric_tag (metric_id, tag_name) VALUES
(1, '漏斗'),
(1, '核心'),
(2, '漏斗'),
(2, '核心'),
(3, '漏斗'),
(4, '留存'),
(5, '额度'),
(6, '支付'),
(7, '支付'),
(7, '核心'),
(8, '支付'),
(8, '核心'),
(9, '支付'),
(10, '支付'),
(11, '规模'),
(12, '规模'),
(13, '资产质量'),
(14, '资产质量'),
(14, '核心'),
(15, '资产质量'),
(16, '催收'),
(17, '规模'),
(18, '规模'),
(19, '规模'),
(20, '规模'),
(21, '规模'),
(22, '规模'),
(23, '体验'),
(24, '触达'),
(25, '触达'),
(26, '状态'),
(27, '状态'),
(27, '核心'),
(28, '状态'),
(29, '状态'),
(30, '状态'),
(30, '核心'),
(31, '状态'),
(32, '状态'),
(33, '状态'),
(34, '状态'),
(35, '状态'),
(36, '状态'),
(37, '名单'),
(38, '名单'),
(39, '额度'),
(40, '额度'),
(41, '模型监控'),
(42, '模型监控'),
(43, '模型监控'),
(44, '实验'),
(45, '中间件'),
(46, '服务'),
(47, '服务'),
(48, '服务'),
(49, '服务'),
(50, '漏斗'),
(50, '核心'),
(51, '漏斗'),
(51, '核心'),
(52, '资产质量'),
(52, '核心'),
(53, '规模'),
(54, '支付'),
(55, '规模'),
(56, '状态'),
(56, '核心'),
(57, '状态'),
(57, '核心')
ON DUPLICATE KEY UPDATE metric_id = metric_id;

-- 维度字典。dim_groups 仅为前端选择器分组的参考（一个维度可属多组）。
CREATE TABLE IF NOT EXISTS metric_dim_def (
    dim_code   VARCHAR(32) NOT NULL COMMENT '维度编码，对应事实表 dim_<dim_code> 列',
    dim_name   VARCHAR(64) NOT NULL COMMENT '维度中文名',
    dim_groups VARCHAR(64) NOT NULL COMMENT '所属领域组，逗号分隔',
    dim_type   VARCHAR(16) NOT NULL DEFAULT 'ENUM' COMMENT 'ENUM=枚举 ID=高基数标识 BAND=区间',
    sort_no    INT         NOT NULL DEFAULT 0 COMMENT '组内排序',
    PRIMARY KEY (dim_code)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='维度字典';

INSERT INTO metric_dim_def (dim_code, dim_name, dim_groups, dim_type, sort_no) VALUES
('channel', '进件渠道', 'funnel,risk', 'ENUM', 1),
('device_model', '机型', 'funnel', 'ENUM', 2),
('region', '地区', 'funnel', 'ENUM', 3),
('carrier', '运营商', 'funnel,payment', 'ENUM', 4),
('customer_lifecycle', '新老客', 'funnel', 'ENUM', 5),
('pay_channel', '通道', 'payment', 'ENUM', 1),
('txn_type', '交易类型', 'payment', 'ENUM', 2),
('amount_band', '金额分段', 'payment', 'BAND', 3),
('customer_segment', '客群分层', 'risk', 'ENUM', 1),
('limit_band', '额度分段', 'risk', 'BAND', 2),
('age_band', '账龄', 'risk', 'BAND', 3),
('model_version', '模型版本', 'model', 'ENUM', 1),
('feature_group', '特征组', 'model', 'ENUM', 2),
('exp_group', '实验分组', 'model', 'ENUM', 3),
('population_tier', '人群分层', 'model', 'ENUM', 4),
('service_instance', '服务实例', 'service', 'ID', 1),
('idc', '机房', 'service', 'ENUM', 2),
('api', '接口', 'service', 'ENUM', 3),
('upstream', '上游依赖', 'service', 'ENUM', 4),
('collect_task', '采集任务', 'data', 'ENUM', 1),
('src_table', '源表', 'data', 'ENUM', 2),
('partition_val', '分区', 'data', 'ENUM', 3),
('schedule_window', '调度窗口', 'data', 'ENUM', 4)
ON DUPLICATE KEY UPDATE dim_code = dim_code;

-- 指标可用维度：声明"这个指标支持从哪些维度下钻"。
-- 故意不灌数据，理由见文件头 [5]。mock 里的参考映射是用正则匹配指标名猜出来的，只能当线索：
--   funnel  → 进件渠道 / 机型 / 地区 / 运营商 / 新老客
--   payment → 通道 / 运营商 / 交易类型 / 金额分段
--   risk    → 客群分层 / 额度分段 / 进件渠道 / 账龄
--   model   → 模型版本 / 特征组 / 实验分组 / 人群分层
--   service → 服务实例 / 机房 / 接口 / 上游依赖
--   data    → 采集任务 / 源表 / 分区 / 调度窗口
CREATE TABLE IF NOT EXISTS metric_dim_scope (
    metric_id  BIGINT      NOT NULL COMMENT 'metric_def.id',
    dim_code   VARCHAR(32) NOT NULL COMMENT 'metric_dim_def.dim_code',
    is_default TINYINT     NOT NULL DEFAULT 0 COMMENT '1=默认下钻维度',
    PRIMARY KEY (metric_id, dim_code)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='指标可用维度（待业务+数据团队声明）';

-- 状态型指标的合法枚举（原 mock 把它塞在 metric_desc 文本里，这里结构化）。
-- tone 给前端配色用：ok=正常 run=观察 err=异常 wait=待处理。
CREATE TABLE IF NOT EXISTS metric_state_enum (
    metric_id  BIGINT      NOT NULL COMMENT 'metric_def.id',
    state_code VARCHAR(64) NOT NULL COMMENT '状态编码，对应事实表 value_code',
    state_name VARCHAR(64) NOT NULL COMMENT '状态中文名',
    tone       VARCHAR(16) DEFAULT NULL COMMENT 'ok/run/err/wait',
    sort_no    INT         NOT NULL DEFAULT 0,
    PRIMARY KEY (metric_id, state_code)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='状态型指标枚举';

INSERT INTO metric_state_enum (metric_id, state_code, state_name, tone, sort_no) VALUES
(26, 'ACTIVE', '生效中', 'ok', 1),
(26, 'PAIDOFF', '已结清', 'ok', 2),
(26, 'OVERDUE', '已逾期', 'err', 3),
(26, 'CANCELLED', '已取消', 'wait', 4),
(27, 'NORMAL', '正常', 'ok', 1),
(27, 'DEGRADED', '降级', 'run', 2),
(27, 'DOWN', '不可用', 'err', 3),
(28, 'NORMAL', '正常', 'ok', 1),
(28, 'DEGRADED', '降级', 'run', 2),
(28, 'DOWN', '不可用', 'err', 3),
(28, 'MAINTENANCE', '维护中', 'wait', 4),
(29, 'PASS', '通过', 'ok', 1),
(29, 'REJECT', '拒绝', 'err', 2),
(29, 'REVIEW', '待复核', 'run', 3),
(29, 'MANUAL', '人工处理', 'wait', 4),
(30, 'COMPLETE', '完整', 'ok', 1),
(30, 'PARTIAL', '部分', 'run', 2),
(30, 'MISSING', '缺失', 'err', 3),
(30, 'TIMEOUT', '超时', 'err', 4),
(31, 'NORMAL', '正常', 'ok', 1),
(31, 'DELAYED', '延迟', 'run', 2),
(31, 'BROKEN', '中断', 'err', 3),
(32, 'RUNNING', '运行中', 'ok', 1),
(32, 'FAILED', '失败', 'err', 2),
(32, 'STOPPED', '已停止', 'run', 3),
(32, 'UNKNOWN', '未知', 'wait', 4),
(33, 'ONLINE', '在线', 'ok', 1),
(33, 'OFFLINE', '离线', 'err', 2),
(33, 'CRASHED', '崩溃', 'err', 3),
(34, 'SYNCED', '已同步', 'ok', 1),
(34, 'OUTDATED', '已过期', 'run', 2),
(34, 'FAILED', '失败', 'err', 3),
(35, 'NORMAL', '正常', 'ok', 1),
(35, 'TOO_UNIFORM', '过于集中', 'run', 2),
(35, 'TOO_HIGH', '偏高', 'err', 3),
(36, 'RUNNING', '运行中', 'ok', 1),
(36, 'DEGRADED', '降级', 'run', 2),
(36, 'STOPPED', '已停止', 'err', 3),
(56, 'NORMAL', '正常', 'ok', 1),
(56, 'DEGRADED', '降级', 'run', 2),
(56, 'DOWN', '不可用', 'err', 3),
(57, 'COMPLETE', '完整', 'ok', 1),
(57, 'PARTIAL', '部分', 'run', 2),
(57, 'MISSING', '缺失', 'err', 3),
(57, 'TIMEOUT', '超时', 'err', 4)
ON DUPLICATE KEY UPDATE metric_id = metric_id;

-- tags → domain_code 的建议映射（请确认后回填 metric_def.domain_code）：
--   漏斗 / 触达 / 体验 / 留存        → funnel
--   支付                            → payment
--   资产质量 / 催收 / 名单 / 额度     → risk
--   模型监控 / 实验                  → model
--   服务 / 中间件                    → service
--   规模 / 状态                      → 不确定（"状态"横跨 data/risk/payment/service，"规模"横跨 payment/risk/funnel），需逐个确认


-- ============================================================
-- 三、权威层：指标取值（各区域 Doris ads.metric_fact 的本地副本）
-- ============================================================
-- 角色：告警引擎唯一读取源（source of truth）。
-- 写入：同步任务①（Doris → MySQL）。只做三件事：照抄 + 时区换算 + 字典冗余展开；
--       不在这里改口径、补空值、改单位 —— 任何"业务转换"都会造出第二套口径。
-- 读取：告警引擎（全量走这里）、复制任务②（增量，游标 = updated_at）。
--
-- 唯一键与 Doris 契约表**完全一致**（A 组 7 列），因此：
--   1) 上游重算后本地 upsert 天然幂等，重复拉取不产生重复行；
--   2) 补数走「按 (project_code, stat_date) 事务内 DELETE + 批量 INSERT」，
--      与 Doris 侧"分区整体覆盖"语义对齐（见 metric_fact_field_mapping.md [3.1]）。
--
-- 刻意不设的列（理由见 metric_fact_field_mapping.md [3]）：
--   无 deleted / is_latest / version_no —— 用日期片整体覆盖代替版本链，永远不存在"两条都是最新"
--   无 ratio_pct 等派生比率          —— avg(比率) != sum(分子)/sum(分母)，派生值一律现场算
--   无 display_value 格式化文案      —— 改个小数位不该回刷全部历史
--   无 is_anomaly / alert_*          —— 事实表是只读事实；补数覆盖分区时不得顺手抹掉告警状态
--   无 synced_at / sync_batch_id     —— 每次都写的列会让 updated_at 每轮都跳，
--                                       MySQL→ES 增量复制直接退化成全量复制（见 [3.5] 与 F 组）
CREATE TABLE IF NOT EXISTS metric_fact (
    id                    BIGINT        NOT NULL AUTO_INCREMENT COMMENT '代理主键，仅为工程便利，无业务含义',

    -- A 组：业务键与维度（与 Doris 同名同序，勿单独改名）
    stat_date             DATE          NOT NULL COMMENT '业务日，区域本地日历日，不做时区换算',
    project_code          VARCHAR(32)   NOT NULL COMMENT '站点：MTN-Uganda / MTN-Ghana',
    metric_code           VARCHAR(64)   NOT NULL COMMENT '指标编码，对齐 metric_def.metric_code；不引用中文名',
    grain                 VARCHAR(16)   NOT NULL COMMENT 'REALTIME/HOURLY/DAILY',
    stat_time             DATETIME      NOT NULL COMMENT '数据时点，区域本地墙上时间',
    dim_channel           VARCHAR(32)   NOT NULL DEFAULT 'ALL' COMMENT 'ALL=该维度未下钻',
    dim_customer_segment  VARCHAR(32)   NOT NULL DEFAULT 'ALL' COMMENT 'ALL=该维度未下钻',

    -- B 组：取值（value_num 与 value_code 互斥，按 metric_def.value_type 二选一）
    value_num             DECIMAL(24,6) DEFAULT NULL COMMENT '数值/比率/统计值；RATIO 存百分数(98.5=98.5%)',
    value_code            VARCHAR(64)   DEFAULT NULL COMMENT '状态枚举值，受 metric_state_enum 约束',
    numerator             DECIMAL(24,6) DEFAULT NULL COMMENT '比率型分子（绝对值，非百分数）',
    denominator           DECIMAL(24,6) DEFAULT NULL COMMENT '比率型分母',

    -- C 组：溯源（原样照抄 Doris，不做本地改写）
    etl_batch_id          VARCHAR(64)   DEFAULT NULL COMMENT '大数据团队批次号，排查/重跑用',
    calc_version          VARCHAR(32)   DEFAULT NULL COMMENT '口径版本；改口径必须 bump，否则新旧口径混算',
    etl_time              DATETIME      DEFAULT NULL COMMENT '上游写入时刻（区域本地）；补数时与 stat_time 相差很远',

    -- D 组：本地附加，为跨区域"可比较性"而存在
    stat_time_utc         DATETIME      DEFAULT NULL COMMENT 'stat_time 换算到 UTC，跨区域排序/对齐用',
    etl_time_utc          DATETIME      DEFAULT NULL COMMENT 'etl_time 换算到 UTC，跨区域比新鲜度用',
    project_tz            VARCHAR(64)   DEFAULT NULL COMMENT '换算依据（如 Africa/Kampala）；审计用，时区规则变更后可反查',

    -- E 组：字典冗余。ES 不能 join，而报表要按领域分组、按单位格式化、AI 归因要按名字模糊搜，
    --     所以把 metric_def 的展示/聚合语义展开到事实行上。代价 = 漂移风险：
    --     字典变更后必须触发一次"冗余列回刷"（只 UPDATE 本组列，不碰 B/C 组）。
    metric_name           VARCHAR(128)  NOT NULL COMMENT '冗余自 metric_def.metric_name',
    domain_code           VARCHAR(16)   DEFAULT NULL COMMENT '冗余自 metric_def.domain_code，报表分组用',
    value_type            VARCHAR(16)   NOT NULL COMMENT '冗余自 metric_def.value_type：NUMBER/STATE',
    agg_type              VARCHAR(16)   NOT NULL COMMENT '冗余自 metric_def.agg_type；ES 报表聚合语义的唯一依据',
    unit                  VARCHAR(16)   DEFAULT NULL COMMENT '冗余自 metric_def.unit',
    scale                 TINYINT       NOT NULL DEFAULT 2 COMMENT '冗余自 metric_def.scale，展示小数位',

    -- F 组：审计
    created_at            DATETIME      NOT NULL DEFAULT CURRENT_TIMESTAMP COMMENT '本平台首次入库时刻',
    updated_at            DATETIME      NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP
                                        COMMENT '业务列最近一次真实变化时刻；同时是 MySQL→ES 的增量游标。约束：upsert 的 UPDATE 子句里绝不能写 updated_at，也不要写"每次都变"的列，否则游标失去变化检测能力',

    PRIMARY KEY (id),
    UNIQUE KEY uk_metric_fact (stat_date, project_code, metric_code, grain, stat_time, dim_channel, dim_customer_segment)
        COMMENT '与 Doris ads.metric_fact 的 UNIQUE KEY 逐列一致，保证 upsert 幂等',
    KEY idx_lookup (project_code, metric_code, grain, stat_time)
        COMMENT '告警取当值/近 N 日序列（最快路径）',
    KEY idx_es_sync (updated_at, id)
        COMMENT '复制任务②的增量游标扫描',
    KEY idx_day (project_code, stat_date, grain)
        COMMENT '按日到齐校验、日粒度报表'
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='指标取值（权威层，Doris 契约表的本地副本）';


-- ============================================================
-- 四、同步游标：两条链路的进度与健康
-- ============================================================
-- 主键 (project_code, grain, target_code)，三刀切，缺一不可：
--   project_code —— 区域是最小失败域。Uganda 的 Magic API 挂了不能拖累 Ghana 的告警。
--   grain        —— DAILY 的 etl_time 变化节奏与 REALTIME 完全不同，
--                   共用游标会让"变化快"的粒度被"变化慢"的粒度拖住（反之则反复空扫）。
--   target_code  —— 两条链路各自独立推进，链路②卡住不该阻塞链路①。
--
-- cursor_time 是"源侧变更时间的高水位"，两条链路语义一致：
--   target=MYSQL：源 = Doris，取 etl_time。查询条件 `etl_time >= cursor_time`
--                 （用 >= 而非 >：同一 etl_time 可能有多行，边界行重复拉取无害，因为 upsert 幂等；
--                  用 > 反而会在"同一时刻多行"时丢数据）
--   target=ES   ：源 = 本库，取 updated_at。同理
-- 注意：**不能用 stat_date 当游标**。上游补数（重算 90 天前的数据）时 stat_date 是旧的、
--       etl_time 是新的；只有 etl_time 型游标能捕获补数。
CREATE TABLE IF NOT EXISTS metric_sync_cursor (
    project_code         VARCHAR(32)  NOT NULL COMMENT '站点',
    grain                VARCHAR(16)  NOT NULL COMMENT '粒度 REALTIME/HOURLY/DAILY',
    target_code          VARCHAR(16)  NOT NULL COMMENT 'MYSQL=Doris→MySQL(任务①) / ES=MySQL→ES(任务②)',
    cursor_time          DATETIME     DEFAULT NULL COMMENT '源侧变更时间高水位；首次同步为 NULL，表示从头（按回看窗口）拉',
    last_batch_id        VARCHAR(64)  DEFAULT NULL COMMENT '本平台自造批次号；与上游 etl_batch_id 区分（那个记在 fact 行上）',
    last_status          VARCHAR(16)  NOT NULL DEFAULT 'PENDING' COMMENT 'PENDING/SUCCESS/PARTIAL/FAILED',
    last_row_count       INT          NOT NULL DEFAULT 0 COMMENT '本次写入/复制的行数',
    consecutive_failures INT          NOT NULL DEFAULT 0 COMMENT '连续失败次数；用于退避与"同步链路本身"的运维告警',
    last_started_at      DATETIME     DEFAULT NULL,
    last_finished_at     DATETIME     DEFAULT NULL,
    last_error           VARCHAR(512) DEFAULT NULL COMMENT '最近一次失败原因（超长截断，避免拖垮整行）',
    created_at           DATETIME     NOT NULL DEFAULT CURRENT_TIMESTAMP,
    updated_at           DATETIME     NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
    PRIMARY KEY (project_code, grain, target_code)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='指标同步游标（按区域×粒度×链路隔离）';


-- ============================================================
-- 五、按日到齐状态：告警评估的前置闸门
-- ============================================================
-- 解决的问题：08:00 评估告警时，若上游晚点或只跑了一半，基于残缺数据评估会误报或静默漏报，
--   而且"值本身看起来完全合法"，事后最难查。
-- 铁律：**取不到数 != 值是 0**。is_ready=0 时必须"跳过该指标组评估 + 发运维通知"，
--   绝不能按缺失值去比阈值（0 < 90% 会立刻打出一堆假 P0）。
--
-- expected_cnt / loaded_cnt 是 Doris metric_etl_batch 的**本地镜像**：
--   告警评估是高频路径，不该为了看一眼"到齐没"就去请求远端 Magic API。
-- local_cnt / local_dim_rows 是我们自己数出来的：
--   local_cnt < expected_cnt      → 上游声明齐了，我们却没拉全 → 抓截断/漏指标的经典信号
--   fetch_truncated=1             → Magic API 返回触达 LIMIT 上限，数据大概率被截断
--   max_etl_time 远早于 checked_at → 上游今天压根没跑（对比后新鲜度不足）
-- is_ready 是这行其他列的纯函数，读时 O(1) 命中，不存在漂移。
CREATE TABLE IF NOT EXISTS metric_day_coverage (
    project_code      VARCHAR(32)  NOT NULL COMMENT '站点',
    grain             VARCHAR(16)  NOT NULL COMMENT '粒度',
    stat_date         DATE         NOT NULL COMMENT '业务日',
    expected_cnt      INT          DEFAULT NULL COMMENT '镜像：上游声明本批应有指标数',
    loaded_cnt        INT          DEFAULT NULL COMMENT '镜像：上游声明实际写入指标数',
    local_cnt         INT          NOT NULL DEFAULT 0 COMMENT '本地 DISTINCT metric_code 数',
    local_dim_rows    INT          NOT NULL DEFAULT 0 COMMENT '本地总行数（含维度下钻）',
    upstream_status   VARCHAR(16)  DEFAULT NULL COMMENT '镜像 metric_etl_batch.status：RUNNING/SUCCESS/FAILED/PARTIAL',
    upstream_batch_id VARCHAR(64)  DEFAULT NULL COMMENT '镜像 metric_etl_batch.batch_id',
    max_etl_time      DATETIME     DEFAULT NULL COMMENT '本地 MAX(etl_time)；新鲜度判断依据',
    fetch_truncated   TINYINT      NOT NULL DEFAULT 0 COMMENT '1=最近一次拉取触达 LIMIT 上限，数据可能被截断',
    is_ready          TINYINT      NOT NULL DEFAULT 0 COMMENT '1=可参与评估。仅当 upstream_status=SUCCESS 且 local_cnt>=expected_cnt 且未截断时为 1',
    not_ready_reason  VARCHAR(255) DEFAULT NULL COMMENT '如 UPSTREAM_FAILED / NOT_YET_LOADED / COUNT_SHORT / TRUNCATED / STALE',
    checked_at        DATETIME     NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP COMMENT '本行最近一次核对时刻',
    PRIMARY KEY (project_code, grain, stat_date),
    KEY idx_checked (checked_at)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='指标按日到齐状态（告警评估前置闸门）';

-- 保留策略：本表按天增长（站点 × 粒度 × 天），量级极小（3 站点 × 3 粒度 × 365 ≈ 3.3k 行/年），
-- 建议保留 400 天以便"去年同日"对比，由清理任务按 stat_date 删除。


-- ============================================================
-- 六、指标血缘：上游来源 / 下游消费
-- ============================================================
-- 为什么单独建表，而不是在 metric_def 上加两个逗号分隔列：
--   ① 血缘是多值的，逗号分隔列没法按节点反查 —— 而"这张表挂了会影响哪些指标"
--      恰恰是故障时第一个要问的问题；
--   ② 节点要带类型（VIEW/ODS/DWD/APP），否则前端只能当字符串渲染，无法据此跳转。
--
-- 两类来源，语义分开，不要混：
--   自动维护：direction=UPSTREAM 且 node_type='VIEW' 的那一行 = metric_def.src_table，
--             由 IndicatorRepository 在新增/编辑指标时同步。它是值的物理来源，是机制保证的事实。
--   人工声明：其余行由数据团队登记（ODS 贴源表、下游看板/数据集）。平台不猜 ——
--             mock 里的 ods.<宽表>_di 是前端拼字符串拼出来的，不是真实血缘，故不灌数据。
CREATE TABLE IF NOT EXISTS metric_lineage (
    id         BIGINT       NOT NULL AUTO_INCREMENT COMMENT '主键',
    metric_id  BIGINT       NOT NULL COMMENT 'metric_def.id',
    direction  VARCHAR(16)  NOT NULL COMMENT 'UPSTREAM=上游来源 DOWNSTREAM=下游消费',
    node       VARCHAR(128) NOT NULL COMMENT '节点名：表名 / 视图名 / 应用数据集名',
    node_type  VARCHAR(16)  NOT NULL DEFAULT 'VIEW' COMMENT 'VIEW=数仓宽表/视图 ODS=贴源层 DWD/DWS=中间层 APP=下游应用或看板',
    sort_no    INT          NOT NULL DEFAULT 0 COMMENT '同方向内展示顺序',
    created_at DATETIME     NOT NULL DEFAULT CURRENT_TIMESTAMP,
    PRIMARY KEY (id),
    UNIQUE KEY uk_lineage (metric_id, direction, node),
    KEY idx_metric (metric_id, direction, sort_no)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='指标血缘（自动维护 VIEW 上游 + 人工声明其余节点）';

-- 初始数据：每条指标一行「上游=自己的宽表」。这是唯一能确定的一条血缘，且必须与 src_table 一致。
INSERT INTO metric_lineage (metric_id, direction, node, node_type, sort_no)
SELECT id, 'UPSTREAM', src_table, 'VIEW', 1
FROM metric_def
WHERE src_table IS NOT NULL AND src_table <> ''
ON DUPLICATE KEY UPDATE node = node;


-- ============================================================
-- 七、指标自检日志：详情抽屉的「连通性自检」
-- ============================================================
-- 自检的语义（结论必须与实际检查过的东西一致，否则比不检查更坏）：
--   source=LOCAL_CHAIN：检查本地权威层是否可评估 —— ①字典可评估（PUBLISHED 且非 OFFLINE）
--                       ②metric_fact 有该指标的数据 ③最新数据点未超过该粒度的 stale-after。
--                       这三条正是告警评估真正依赖的前提，全部离线可查，不受远端抖动影响。
--   source=REMOTE_PROBE：经 Magic API 对远端做最小查询探活（尚未实现，见
--                       docs/data/db/indicator_dict.md 的「未做与待办」）。远端探活只是锦上添花：
--                       远端通不通最终由同步链路暴露，而告警只看本地权威层。
-- 一次自检插一行，详情页取最新一行。不更新旧行 —— 自检历史本身就是「链路抖没抖」的证据。
CREATE TABLE IF NOT EXISTS metric_check_log (
    id           BIGINT       NOT NULL AUTO_INCREMENT COMMENT '主键',
    metric_id    BIGINT       NOT NULL COMMENT 'metric_def.id',
    project_code VARCHAR(32)  NOT NULL COMMENT '站点快照（指标换了站点后仍可追溯当时查的是哪个区域）',
    source       VARCHAR(16)  NOT NULL COMMENT 'LOCAL_CHAIN / REMOTE_PROBE',
    ok           TINYINT      NOT NULL COMMENT '1=通过 0=未通过',
    note         VARCHAR(512) NOT NULL COMMENT '结论说明。失败时必须写清卡在哪一步，不许只写「失败」',
    cost_ms      INT          NOT NULL DEFAULT 0 COMMENT '自检耗时',
    checked_by   VARCHAR(64)  DEFAULT NULL COMMENT '触发人（JWT 登录名）；空=系统或调度触发',
    checked_at   DATETIME     NOT NULL DEFAULT CURRENT_TIMESTAMP COMMENT '自检时刻',
    PRIMARY KEY (id),
    KEY idx_metric_time (metric_id, checked_at)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='指标自检日志';

-- 保留策略：增长极慢（人工点一次才写一行），建议保留 180 天，按 checked_at 删除。


-- ============================================================
-- 八、告警规则引用（最小占位，字段由告警规则模块扩充）
-- ============================================================
-- 为什么现在就建：指标字典页有两处强依赖，不能等告警模块落地 ——
--   ① 列表的「关联告警」列（ruleCount）；
--   ② 删除保护：被启用规则引用的指标不许删，否则规则评估器会拿到悬空引用。
--      这是"静默错数"的典型来源：指标没了 → 规则查不到值 → 看起来像"没触发"。
--
-- 边界声明（写清楚，避免以后两套表打架）：
--   这两张表只声明「指标引用关系」所需的最小列。告警规则模块落地时，
--   若它自带 alert_rule / alert_rule_condition 定义，以它的为准并替换本段；
--   届时只需同步改 IndicatorRepository 里那两条 SQL（见 docs/data/db/indicator_dict.md）。
-- 刻意不做的列：threshold / op / receivers / channels / cycle 等规则语义全部不在这里 ——
--   它们属于规则模块，在这里放半套只会让同一件事有两个定义。
CREATE TABLE IF NOT EXISTS alert_rule (
    id           BIGINT       NOT NULL AUTO_INCREMENT COMMENT '规则主键',
    project_code VARCHAR(32)  NOT NULL COMMENT '站点',
    rule_name    VARCHAR(128) NOT NULL COMMENT '规则名（血缘与展示用）',
    enabled      TINYINT      NOT NULL DEFAULT 1 COMMENT '1=启用。「关联告警」只统计启用中的规则',
    created_at   DATETIME     NOT NULL DEFAULT CURRENT_TIMESTAMP,
    updated_at   DATETIME     NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP,
    PRIMARY KEY (id),
    KEY idx_project (project_code, enabled)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='告警规则（最小占位：仅承载指标引用关系）';

-- 一条条件引用一个指标。同一规则在多个条件里引用同一指标时占位表只留一行：
-- 引用计数只关心「有没有引用」，不关心引用几次，计数一律用 COUNT(DISTINCT rule_id)。
CREATE TABLE IF NOT EXISTS alert_rule_condition (
    rule_id   BIGINT NOT NULL COMMENT 'alert_rule.id',
    metric_id BIGINT NOT NULL COMMENT 'metric_def.id',
    sort_no   INT    NOT NULL DEFAULT 0 COMMENT '条件在规则内的顺序',
    PRIMARY KEY (rule_id, metric_id),
    KEY idx_metric (metric_id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COMMENT='告警规则条件（最小占位：一条条件引用一个指标）';


-- ============================================================
-- 附：既有库增量升级（新库跳过本段）
-- ============================================================
-- 本文件是全量建库脚本，CREATE TABLE IF NOT EXISTS 对已存在的表不会加列。
-- 若库建于本次改动之前，需手工执行下面两行（新库执行会报 Duplicate column，属正常）：
--   ALTER TABLE metric_def ADD COLUMN indicator_kind VARCHAR(16) NOT NULL DEFAULT 'NUMERIC'
--       COMMENT '页面类型分类' AFTER metric_desc;
--   ALTER TABLE metric_def ADD COLUMN sql_text TEXT DEFAULT NULL
--       COMMENT '口径 SQL 正文' AFTER src_sql_path;

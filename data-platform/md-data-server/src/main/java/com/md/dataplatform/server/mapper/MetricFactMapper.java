package com.md.dataplatform.server.mapper;

import com.md.dataplatform.model.metric.Grain;
import com.md.dataplatform.model.metric.MetricFactRow;
import com.md.dataplatform.server.repository.DayAggregate;
import com.md.dataplatform.server.repository.MetricLatestValue;
import com.md.dataplatform.server.repository.MetricSeriesRow;
import org.apache.ibatis.annotations.Arg;
import org.apache.ibatis.annotations.ConstructorArgs;
import org.apache.ibatis.annotations.Delete;
import org.apache.ibatis.annotations.Insert;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.List;

/**
 * 指标取值权威表（{@code metric_fact}）的 Mapper。
 *
 * <p><b>不继承 {@code BaseMapper}</b>：本表的写入方式是 upsert、读取是聚合与游标增量，
 * {@code BaseMapper} 的「按主键增删改查」在这里一个都用不上。写成显式 SQL，
 * 看的人一眼就知道真正跑的是什么。
 *
 * <p>本地业务键是 {@code uk_metric_fact} 那 7 列（业务日 × 站点 × 指标 × 粒度 ×
 * 时点 × 两个维度），代理主键 {@code id} 只服务工程便利，所以 upsert 靠唯一键去重，
 * 不靠 id。
 *
 * <p>聚合查询（{@link #aggregateByDay} / {@link #findLatestValues} / {@link #findSeriesRows}）
 * 的返回类型是**不可变 record**，因此用 {@link ConstructorArgs} 显式声明列到构造参数的对应。
 * 不依赖「按名字自动装配构造参数」的配置开关 —— 那个开关一旦被改，错的是顺序而不是报错，
 * 属于最难查的一类问题。
 */
public interface MetricFactMapper {

    /** 写入用列清单，顺序与 {@link #upsertBatch} 的占位符严格一致。 */
    String INSERT_COLUMNS = """
            stat_date, project_code, metric_code, grain, stat_time,
            dim_channel, dim_customer_segment,
            value_num, value_code, numerator, denominator,
            etl_batch_id, calc_version, etl_time,
            stat_time_utc, etl_time_utc, project_tz,
            metric_name, domain_code, value_type, agg_type, unit, scale
            """;

    String SELECT_COLUMNS = INSERT_COLUMNS + ", created_at, updated_at";

    /**
     * 增量 upsert。冲突时只更新值列与冗余列，**刻意不碰** {@code created_at} / {@code updated_at}：
     * {@code updated_at} 靠 DDL 的 {@code ON UPDATE CURRENT_TIMESTAMP} 自动推进，
     * 而 MySQL 只在「至少一列的值真的变了」时才推进它 —— 这正是链路②增量复制的游标依据。
     * 一旦在这里显式写 {@code updated_at = NOW()}，游标立刻失去变化检测能力，链路②退化成每轮全量。
     *
     * <p>行别名 {@code AS new} 需要 MySQL ≥ 8.0.19（见 ARCHITECTURE.md 的前置条件）。
     */
    @Insert("""
            <script>
            INSERT INTO metric_fact (
            """ + INSERT_COLUMNS + """
            ) VALUES
            <foreach collection="rows" item="row" separator=",">
                (#{row.statDate}, #{row.projectCode}, #{row.metricCode}, #{row.grain}, #{row.statTime},
                 #{row.dimChannel}, #{row.dimCustomerSegment},
                 #{row.valueNum}, #{row.valueCode}, #{row.numerator}, #{row.denominator},
                 #{row.etlBatchId}, #{row.calcVersion}, #{row.etlTime},
                 #{row.statTimeUtc}, #{row.etlTimeUtc}, #{row.projectTz},
                 #{row.metricName}, #{row.domainCode}, #{row.valueType}, #{row.aggType},
                 #{row.unit}, #{row.scale})
            </foreach>
            AS new
            ON DUPLICATE KEY UPDATE
                value_num = new.value_num,
                value_code = new.value_code,
                numerator = new.numerator,
                denominator = new.denominator,
                etl_batch_id = new.etl_batch_id,
                calc_version = new.calc_version,
                etl_time = new.etl_time,
                stat_time_utc = new.stat_time_utc,
                etl_time_utc = new.etl_time_utc,
                project_tz = new.project_tz,
                metric_name = new.metric_name,
                domain_code = new.domain_code,
                value_type = new.value_type,
                agg_type = new.agg_type,
                unit = new.unit,
                scale = new.scale
            </script>
            """)
    int upsertBatch(@Param("rows") List<MetricFactRow> rows);

    /** 删除某 (站点, 粒度, 业务日) 的全部行，供整日重建。 */
    @Delete("""
            DELETE FROM metric_fact
            WHERE project_code = #{projectCode} AND grain = #{grain} AND stat_date = #{statDate}
            """)
    int deleteDay(@Param("projectCode") String projectCode,
                  @Param("grain") Grain grain,
                  @Param("statDate") LocalDate statDate);

    /**
     * 取自 {@code from} 起发生变化的行（链路②的输入）。
     *
     * <p>游标为空时由调用方传 {@code 1970-01-01} 兜底：首次复制会分批把全表搬过去，
     * 每批 {@code limit} 行，配合幂等的 {@code _id} 重复搬运无害。
     */
    @Select("SELECT " + SELECT_COLUMNS + """

            FROM metric_fact
            WHERE project_code = #{projectCode} AND grain = #{grain} AND updated_at >= #{from}
            ORDER BY updated_at, id
            LIMIT #{limit}
            """)
    List<MetricFactRow> findChangedSince(@Param("projectCode") String projectCode,
                                         @Param("grain") Grain grain,
                                         @Param("from") LocalDateTime from,
                                         @Param("limit") int limit);

    /** 某业务日的全部行。 */
    @Select("SELECT " + SELECT_COLUMNS + """

            FROM metric_fact
            WHERE project_code = #{projectCode} AND grain = #{grain} AND stat_date = #{statDate}
            ORDER BY metric_code, stat_time, dim_channel, dim_customer_segment
            """)
    List<MetricFactRow> findByDay(@Param("projectCode") String projectCode,
                                  @Param("grain") Grain grain,
                                  @Param("statDate") LocalDate statDate);

    /** 按日汇总，供到齐闸门使用。 */
    @Select("""
            SELECT stat_date,
                   COUNT(DISTINCT metric_code) AS local_cnt,
                   COUNT(*)                    AS local_dim_rows,
                   MAX(etl_time)               AS max_etl_time
            FROM metric_fact
            WHERE project_code = #{projectCode} AND grain = #{grain}
              AND stat_date BETWEEN #{from} AND #{to}
            GROUP BY stat_date
            """)
    @ConstructorArgs({
            @Arg(column = "stat_date", javaType = LocalDate.class),
            @Arg(column = "local_cnt", javaType = int.class),
            @Arg(column = "local_dim_rows", javaType = int.class),
            @Arg(column = "max_etl_time", javaType = LocalDateTime.class)
    })
    List<DayAggregate> aggregateByDay(@Param("projectCode") String projectCode,
                                      @Param("grain") Grain grain,
                                      @Param("from") LocalDate from,
                                      @Param("to") LocalDate to);

    /**
     * 每个指标的最新未下钻取值（页面「当前值」）。
     *
     * <p>只认 {@code dim_channel='ALL'} 且 {@code dim_customer_segment='ALL'} 的行：
     * 维度下钻行的值是子集口径，拿它当整体值会让「当前值」随最后写入的维度随机变化 ——
     * 页面看起来正常，数字却是错的。
     *
     * <p>{@code ORDER BY f.id DESC} 让并列时点有确定的取舍（取最后写入的那条），
     * 调用方再对并列情况告警，而不是安静地随便挑一条。
     */
    @Select("""
            SELECT f.metric_code, f.stat_date, f.stat_time, f.stat_time_utc, f.value_num, f.value_code
            FROM metric_fact f
            JOIN (
                SELECT metric_code, MAX(stat_time) AS max_stat_time
                FROM metric_fact
                WHERE project_code = #{projectCode}
                  AND dim_channel = 'ALL' AND dim_customer_segment = 'ALL'
                GROUP BY metric_code
            ) latest ON latest.metric_code = f.metric_code AND latest.max_stat_time = f.stat_time
            WHERE f.project_code = #{projectCode}
              AND f.dim_channel = 'ALL' AND f.dim_customer_segment = 'ALL'
            ORDER BY f.metric_code, f.id DESC
            """)
    @ConstructorArgs({
            @Arg(column = "metric_code", javaType = String.class),
            @Arg(column = "stat_date", javaType = LocalDate.class),
            @Arg(column = "stat_time", javaType = LocalDateTime.class),
            @Arg(column = "stat_time_utc", javaType = LocalDateTime.class),
            @Arg(column = "value_num", javaType = BigDecimal.class),
            @Arg(column = "value_code", javaType = String.class)
    })
    List<MetricLatestValue> findLatestValues(@Param("projectCode") String projectCode);

    /** 某指标在权威层的最新业务日；没有任何数据时返回 {@code null}。走势窗口的右端锚点。 */
    @Select("""
            SELECT MAX(stat_date) FROM metric_fact
            WHERE project_code = #{projectCode} AND metric_code = #{metricCode}
              AND dim_channel = 'ALL' AND dim_customer_segment = 'ALL'
            """)
    LocalDate findMaxStatDate(@Param("projectCode") String projectCode,
                              @Param("metricCode") String metricCode);

    /**
     * 某指标在 [from, to] 内全部未下钻原始行，供逐日聚合。
     *
     * <p>取原始行而不是直接 {@code GROUP BY}：逐日聚合规则取决于 {@code agg_type}
     * （比率型要回到分子分母重算，不能对百分比求平均），规则放在 Java 里才测得动。
     */
    @Select("""
            SELECT stat_date, stat_time, value_num, numerator, denominator
            FROM metric_fact
            WHERE project_code = #{projectCode}
              AND metric_code = #{metricCode}
              AND stat_date BETWEEN #{from} AND #{to}
              AND dim_channel = 'ALL' AND dim_customer_segment = 'ALL'
            ORDER BY stat_date, stat_time, id
            """)
    @ConstructorArgs({
            @Arg(column = "stat_date", javaType = LocalDate.class),
            @Arg(column = "stat_time", javaType = LocalDateTime.class),
            @Arg(column = "value_num", javaType = BigDecimal.class),
            @Arg(column = "numerator", javaType = BigDecimal.class),
            @Arg(column = "denominator", javaType = BigDecimal.class)
    })
    List<MetricSeriesRow> findSeriesRows(@Param("projectCode") String projectCode,
                                         @Param("metricCode") String metricCode,
                                         @Param("from") LocalDate from,
                                         @Param("to") LocalDate to);
}

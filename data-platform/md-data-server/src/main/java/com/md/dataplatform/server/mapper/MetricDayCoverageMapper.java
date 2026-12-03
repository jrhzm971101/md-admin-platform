package com.md.dataplatform.server.mapper;

import com.md.dataplatform.model.metric.Grain;
import com.md.dataplatform.model.metric.MetricDayCoverage;
import org.apache.ibatis.annotations.Insert;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Result;
import org.apache.ibatis.annotations.ResultMap;
import org.apache.ibatis.annotations.Results;
import org.apache.ibatis.annotations.Select;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.List;

/**
 * 按日到齐状态的读写（{@code metric_day_coverage}）。
 *
 * <p>主键是 {@code (project_code, grain, stat_date)} 复合键，没有单列代理主键，
 * 所以不继承 {@code BaseMapper}，读写都写成显式 SQL。
 *
 * <p>结果映射逐列写死，其中最要紧的一列是 {@code is_ready → ready}：
 * 属性名少了 {@code is_} 前缀，靠自动映射根本对不上，而读错的后果是
 * **闸门永远认为这一天没到齐，告警静默停摆** —— 页面看不出来，出了事也很难查。
 * 这种「映射不上就静默留默认值」的地方，一律显式写死。
 */
public interface MetricDayCoverageMapper {

    /** 查询列清单，顺序与 {@link #upsert} 的占位符严格一致。 */
    String COLUMNS = """
            project_code, grain, stat_date, expected_cnt, loaded_cnt, local_cnt, local_dim_rows,
            upstream_status, upstream_batch_id, max_etl_time, fetch_truncated, is_ready,
            not_ready_reason, checked_at
            """;

    /**
     * upsert 一天的到齐状态。
     *
     * <p>{@code checkedAt} 单独作为参数传入，不直接取对象的字段：这一列是 NOT NULL，
     * 而 upsert 撞主键时**不会**回落到 DDL 的默认值（那条默认值只在 INSERT 分支生效）。
     * 传 null 进去就是往 NOT NULL 列写 null，直接报错；所以由调用方在缺省时补当前时刻。
     *
     * <p>行别名 {@code AS new} 需要 MySQL ≥ 8.0.19（见 ARCHITECTURE.md 的前置条件）。
     */
    @Insert("""
            INSERT INTO metric_day_coverage (
            """ + COLUMNS + """
            ) VALUES (#{coverage.projectCode}, #{coverage.grain}, #{coverage.statDate},
                      #{coverage.expectedCnt}, #{coverage.loadedCnt}, #{coverage.localCnt},
                      #{coverage.localDimRows}, #{coverage.upstreamStatus}, #{coverage.upstreamBatchId},
                      #{coverage.maxEtlTime}, #{coverage.fetchTruncated}, #{coverage.ready},
                      #{coverage.notReadyReason}, #{checkedAt})
            AS new
            ON DUPLICATE KEY UPDATE
                expected_cnt = new.expected_cnt,
                loaded_cnt = new.loaded_cnt,
                local_cnt = new.local_cnt,
                local_dim_rows = new.local_dim_rows,
                upstream_status = new.upstream_status,
                upstream_batch_id = new.upstream_batch_id,
                max_etl_time = new.max_etl_time,
                fetch_truncated = new.fetch_truncated,
                is_ready = new.is_ready,
                not_ready_reason = new.not_ready_reason,
                checked_at = new.checked_at
            """)
    int upsert(@Param("coverage") MetricDayCoverage coverage,
               @Param("checkedAt") LocalDateTime checkedAt);

    @Select("SELECT " + COLUMNS + """

            FROM metric_day_coverage
            WHERE project_code = #{projectCode} AND grain = #{grain} AND stat_date = #{statDate}
            """)
    @Results(id = "metricDayCoverageMap", value = {
            @Result(column = "project_code", property = "projectCode"),
            @Result(column = "grain", property = "grain"),
            @Result(column = "stat_date", property = "statDate"),
            @Result(column = "expected_cnt", property = "expectedCnt"),
            @Result(column = "loaded_cnt", property = "loadedCnt"),
            @Result(column = "local_cnt", property = "localCnt"),
            @Result(column = "local_dim_rows", property = "localDimRows"),
            @Result(column = "upstream_status", property = "upstreamStatus"),
            @Result(column = "upstream_batch_id", property = "upstreamBatchId"),
            @Result(column = "max_etl_time", property = "maxEtlTime"),
            @Result(column = "fetch_truncated", property = "fetchTruncated"),
            @Result(column = "is_ready", property = "ready"),
            @Result(column = "not_ready_reason", property = "notReadyReason"),
            @Result(column = "checked_at", property = "checkedAt")
    })
    List<MetricDayCoverage> find(@Param("projectCode") String projectCode,
                                 @Param("grain") Grain grain,
                                 @Param("statDate") LocalDate statDate);

    @Select("SELECT " + COLUMNS + """

            FROM metric_day_coverage
            WHERE project_code = #{projectCode} AND grain = #{grain}
              AND stat_date BETWEEN #{from} AND #{to}
            ORDER BY stat_date
            """)
    @ResultMap("metricDayCoverageMap")
    List<MetricDayCoverage> findRange(@Param("projectCode") String projectCode,
                                      @Param("grain") Grain grain,
                                      @Param("from") LocalDate from,
                                      @Param("to") LocalDate to);
}

package com.md.dataplatform.server.mapper;

import com.md.dataplatform.model.metric.Grain;
import com.md.dataplatform.model.metric.MetricSyncCursor;
import org.apache.ibatis.annotations.Insert;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Result;
import org.apache.ibatis.annotations.ResultMap;
import org.apache.ibatis.annotations.Results;
import org.apache.ibatis.annotations.Select;

import java.util.List;

/**
 * 同步游标的读写（{@code metric_sync_cursor}）。
 *
 * <p>主键是 {@code (project_code, grain, target_code)} 复合键，没有单列代理主键，
 * 所以**不继承 {@code BaseMapper}** —— 它那套按 id 的方法在这里一个都用不上，
 * 继承过来只会让读代码的人以为「游标是按 id 找的」。
 *
 * <p>结果映射**逐列写死**（见 {@link #find} 上的 {@code @Results}），不用下划线转驼峰自动映射。原因有两个，
 * 都会造成「看起来正常、值是错的」：
 * <ul>
 *   <li>{@code target_code} 对应的属性叫 {@code target}，自动映射只会去找 {@code targetCode}，
 *       找不到就静默留 null —— 于是一行游标读出来 target 为空，链路判断直接错位；</li>
 *   <li>自动映射依赖全局配置开关，改一次配置就静默改变行为。映射这种事写在代码里最便宜。</li>
 * </ul>
 */
public interface MetricSyncCursorMapper {

    /** 查询列清单，顺序与 {@link #upsert} 的占位符严格一致。 */
    String COLUMNS = """
            project_code, grain, target_code, cursor_time, last_batch_id, last_status,
            last_row_count, consecutive_failures, last_started_at, last_finished_at, last_error
            """;

    /**
     * 增量 upsert。主键撞了就只更新游标列，{@code created_at} 一律不动。
     *
     * <p>三个 NOT NULL 列里，{@code last_row_count} 与 {@code consecutive_failures} 用
     * {@code IFNULL} 兜 0：游标对象在「首次同步、还没跑完」的中间态下这两个字段可能是 null，
     * 补在这里而不是补在调用方，是为了让「写游标」这件事只有一处需要看。
     *
     * <p>行别名 {@code AS new} 需要 MySQL ≥ 8.0.19（见 ARCHITECTURE.md 的前置条件）。
     */
    @Insert("""
            INSERT INTO metric_sync_cursor (
            """ + COLUMNS + """
            ) VALUES (#{cursor.projectCode}, #{cursor.grain}, #{cursor.target}, #{cursor.cursorTime},
                      #{cursor.lastBatchId}, #{cursor.lastStatus},
                      IFNULL(#{cursor.lastRowCount}, 0), IFNULL(#{cursor.consecutiveFailures}, 0),
                      #{cursor.lastStartedAt}, #{cursor.lastFinishedAt}, #{cursor.lastError})
            AS new
            ON DUPLICATE KEY UPDATE
                cursor_time = new.cursor_time,
                last_batch_id = new.last_batch_id,
                last_status = new.last_status,
                last_row_count = new.last_row_count,
                consecutive_failures = new.consecutive_failures,
                last_started_at = new.last_started_at,
                last_finished_at = new.last_finished_at,
                last_error = new.last_error
            """)
    int upsert(@Param("cursor") MetricSyncCursor cursor);

    @Select("SELECT " + COLUMNS + """

            FROM metric_sync_cursor
            WHERE project_code = #{projectCode} AND grain = #{grain} AND target_code = #{targetCode}
            """)
    @Results(id = "metricSyncCursorMap", value = {
            @Result(column = "project_code", property = "projectCode"),
            @Result(column = "grain", property = "grain"),
            @Result(column = "target_code", property = "target"),
            @Result(column = "cursor_time", property = "cursorTime"),
            @Result(column = "last_batch_id", property = "lastBatchId"),
            @Result(column = "last_status", property = "lastStatus"),
            @Result(column = "last_row_count", property = "lastRowCount"),
            @Result(column = "consecutive_failures", property = "consecutiveFailures"),
            @Result(column = "last_started_at", property = "lastStartedAt"),
            @Result(column = "last_finished_at", property = "lastFinishedAt"),
            @Result(column = "last_error", property = "lastError")
    })
    List<MetricSyncCursor> find(@Param("projectCode") String projectCode,
                                @Param("grain") Grain grain,
                                @Param("targetCode") String targetCode);

    @Select("SELECT " + COLUMNS + " FROM metric_sync_cursor"
            + " ORDER BY project_code, grain, target_code")
    @ResultMap("metricSyncCursorMap")
    List<MetricSyncCursor> findAll();
}

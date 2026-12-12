package com.md.agentplatform.server.analytics.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.md.agentplatform.server.analytics.AnalyticsRows;
import com.md.agentplatform.server.analytics.entity.ModelCallFactEntity;
import org.apache.ibatis.annotations.Delete;
import org.apache.ibatis.annotations.Insert;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;

import java.util.List;

/** 模型调用事实的写入与运营聚合查询。 */
@Mapper
public interface AnalyticsMapper extends BaseMapper<ModelCallFactEntity> {

    /**
     * 模型事件可能因框架重放或历史重复中间件被重复消费；call_id 是事件对象 id，
     * 相同 call_id 必须只保留一行，重复写入不能制造告警或重复计数。
     */
    @Insert("""
            INSERT INTO md_model_call_fact (
                call_id, request_id, trace_id, run_id, parent_run_id, occurred_at_ms,
                provider, model_key, model_name, operation_type, agent_name, user_id, source,
                input_tokens, cached_tokens, cache_creation_tokens, output_tokens,
                reasoning_tokens, tool_prompt_tokens, total_tokens,
                latency_ms, upstream_duration_ms, status, error_code
            ) VALUES (
                #{callId}, #{requestId}, #{traceId}, #{runId}, #{parentRunId}, #{occurredAtMs},
                #{provider}, #{modelKey}, #{modelName}, #{operationType}, #{agentName}, #{userId}, #{source},
                #{inputTokens}, #{cachedTokens}, #{cacheCreationTokens}, #{outputTokens},
                #{reasoningTokens}, #{toolPromptTokens}, #{totalTokens},
                #{latencyMs}, #{upstreamDurationMs}, #{status}, #{errorCode}
            )
            ON DUPLICATE KEY UPDATE call_id = VALUES(call_id)
            """)
    int insertIgnoreDuplicate(ModelCallFactEntity fact);

    String FILTERS = " WHERE occurred_at_ms &gt;= #{fromMs} AND occurred_at_ms &lt; #{toMs}"
            + " <if test='provider != null and provider != \"\"'> AND provider = #{provider}</if>"
            + " <if test='modelKey != null and modelKey != \"\"'> AND model_key = #{modelKey}</if>"
            + " <if test='agentName != null and agentName != \"\"'> AND agent_name = #{agentName}</if>"
            + " <if test='userId != null and userId != \"\"'> AND user_id = #{userId}</if>"
            + " <if test='source != null and source != \"\"'> AND source = #{source}</if>";

    @Select("<script>SELECT COUNT(*) AS requests,"
            + " COALESCE(SUM(input_tokens), 0) AS inputTokens,"
            + " COALESCE(SUM(output_tokens), 0) AS outputTokens,"
            + " COALESCE(SUM(cached_tokens), 0) AS cachedTokens,"
            + " COALESCE(SUM(total_tokens), 0) AS totalTokens,"
            + " COALESCE(SUM(CASE WHEN status &lt;&gt; 'SUCCESS' THEN 1 ELSE 0 END), 0) AS errors,"
            + " COUNT(DISTINCT agent_name) AS activeAgents"
            + " FROM md_model_call_fact" + FILTERS + "</script>")
    AnalyticsRows.MetricRow summary(
            @Param("fromMs") long fromMs,
            @Param("toMs") long toMs,
            @Param("provider") String provider,
            @Param("modelKey") String modelKey,
            @Param("agentName") String agentName,
            @Param("userId") String userId,
            @Param("source") String source);

    @Select("<script>SELECT FLOOR(occurred_at_ms / #{bucketMs}) * #{bucketMs} AS bucketStartMs,"
            + " COUNT(*) AS requests,"
            + " COALESCE(SUM(input_tokens), 0) AS inputTokens,"
            + " COALESCE(SUM(output_tokens), 0) AS outputTokens,"
            + " COALESCE(SUM(total_tokens), 0) AS totalTokens,"
            + " COALESCE(SUM(CASE WHEN status &lt;&gt; 'SUCCESS' THEN 1 ELSE 0 END), 0) AS errors"
            + " FROM md_model_call_fact" + FILTERS
            + " GROUP BY bucketStartMs ORDER BY bucketStartMs</script>")
    List<AnalyticsRows.SeriesRow> series(
            @Param("fromMs") long fromMs,
            @Param("toMs") long toMs,
            @Param("bucketMs") long bucketMs,
            @Param("provider") String provider,
            @Param("modelKey") String modelKey,
            @Param("agentName") String agentName,
            @Param("userId") String userId,
            @Param("source") String source);

    @Select("<script>SELECT model_key AS modelKey, provider, MAX(model_name) AS modelName,"
            + " COUNT(*) AS requests,"
            + " COALESCE(SUM(input_tokens), 0) AS inputTokens,"
            + " COALESCE(SUM(output_tokens), 0) AS outputTokens,"
            + " COALESCE(SUM(cached_tokens), 0) AS cachedTokens,"
            + " COALESCE(SUM(total_tokens), 0) AS totalTokens,"
            + " COALESCE(SUM(CASE WHEN status &lt;&gt; 'SUCCESS' THEN 1 ELSE 0 END), 0) AS errors,"
            + " COALESCE(ROUND(AVG(latency_ms)), 0) AS averageLatencyMs"
            + " FROM md_model_call_fact" + FILTERS
            + " GROUP BY model_key, provider ORDER BY totalTokens DESC, requests DESC LIMIT 50</script>")
    List<AnalyticsRows.ModelRow> byModel(
            @Param("fromMs") long fromMs,
            @Param("toMs") long toMs,
            @Param("provider") String provider,
            @Param("modelKey") String modelKey,
            @Param("agentName") String agentName,
            @Param("userId") String userId,
            @Param("source") String source);

    @Select("<script>SELECT COALESCE(agent_name, '') AS dimensionKey, COUNT(*) AS requests,"
            + " COALESCE(SUM(total_tokens), 0) AS totalTokens,"
            + " COALESCE(SUM(CASE WHEN status &lt;&gt; 'SUCCESS' THEN 1 ELSE 0 END), 0) AS errors"
            + " FROM md_model_call_fact" + FILTERS
            + " GROUP BY agent_name ORDER BY totalTokens DESC, requests DESC LIMIT 30</script>")
    List<AnalyticsRows.DimensionRow> byAgent(
            @Param("fromMs") long fromMs, @Param("toMs") long toMs,
            @Param("provider") String provider, @Param("modelKey") String modelKey,
            @Param("agentName") String agentName, @Param("userId") String userId,
            @Param("source") String source);

    @Select("<script>SELECT COALESCE(user_id, '') AS dimensionKey, COUNT(*) AS requests,"
            + " COALESCE(SUM(total_tokens), 0) AS totalTokens,"
            + " COALESCE(SUM(CASE WHEN status &lt;&gt; 'SUCCESS' THEN 1 ELSE 0 END), 0) AS errors"
            + " FROM md_model_call_fact" + FILTERS
            + " GROUP BY user_id ORDER BY totalTokens DESC, requests DESC LIMIT 30</script>")
    List<AnalyticsRows.DimensionRow> byUser(
            @Param("fromMs") long fromMs, @Param("toMs") long toMs,
            @Param("provider") String provider, @Param("modelKey") String modelKey,
            @Param("agentName") String agentName, @Param("userId") String userId,
            @Param("source") String source);

    @Select("<script>SELECT COALESCE(source, '') AS dimensionKey, COUNT(*) AS requests,"
            + " COALESCE(SUM(total_tokens), 0) AS totalTokens,"
            + " COALESCE(SUM(CASE WHEN status &lt;&gt; 'SUCCESS' THEN 1 ELSE 0 END), 0) AS errors"
            + " FROM md_model_call_fact" + FILTERS
            + " GROUP BY source ORDER BY requests DESC</script>")
    List<AnalyticsRows.DimensionRow> bySource(
            @Param("fromMs") long fromMs, @Param("toMs") long toMs,
            @Param("provider") String provider, @Param("modelKey") String modelKey,
            @Param("agentName") String agentName, @Param("userId") String userId,
            @Param("source") String source);

    @Select("<script>SELECT COUNT(*) AS calls,"
            + " COALESCE(SUM(total_tokens), 0) AS totalTokens"
            + " FROM md_model_call_fact WHERE occurred_at_ms &gt;= #{fromMs}"
            + " AND occurred_at_ms &lt; #{toMs}"
            + " <if test='provider != null and provider != \"\"'> AND provider = #{provider}</if>"
            + " <if test='modelKey != null and modelKey != \"\"'> AND model_key = #{modelKey}</if>"
            + " <if test='agentName != null and agentName != \"\"'> AND agent_name = #{agentName}</if>"
            + " <if test='userId != null and userId != \"\"'> AND user_id = #{userId}</if>"
            + " <if test='source != null and source != \"\"'> AND source = #{source}</if>"
            + "</script>")
    AnalyticsRows.MetricRow currentWindow(
            @Param("fromMs") long fromMs,
            @Param("toMs") long toMs,
            @Param("provider") String provider,
            @Param("modelKey") String modelKey,
            @Param("agentName") String agentName,
            @Param("userId") String userId,
            @Param("source") String source);

    @Delete("DELETE FROM md_model_call_fact WHERE occurred_at_ms < #{beforeMs}")
    int deleteBefore(@Param("beforeMs") long beforeMs);
}

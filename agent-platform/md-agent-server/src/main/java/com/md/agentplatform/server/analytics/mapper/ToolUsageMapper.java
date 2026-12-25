package com.md.agentplatform.server.analytics.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.md.agentplatform.server.analytics.AnalyticsRows;
import com.md.agentplatform.server.analytics.entity.ToolCallFactEntity;
import org.apache.ibatis.annotations.Delete;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;

import java.util.List;

/** 工具、Skill、MCP 使用事实。 */
@Mapper
public interface ToolUsageMapper extends BaseMapper<ToolCallFactEntity> {

    @Select("<script>SELECT tool_name AS toolName, tool_category AS toolCategory,"
            + " resource_name AS resourceName, COUNT(*) AS calls,"
            + " COALESCE(SUM(CASE WHEN status NOT IN ('SUCCESS', 'LOADED', 'CONNECTED') THEN 1 ELSE 0 END), 0) AS errors,"
            + " COALESCE(ROUND(AVG(duration_ms)), 0) AS averageDurationMs,"
            + " MAX(occurred_at_ms) AS lastCalledAtMs"
            + " FROM md_tool_call_fact"
            + " WHERE occurred_at_ms &gt;= #{fromMs} AND occurred_at_ms &lt; #{toMs}"
            + " AND tool_name IS NOT NULL"
            + " <if test='category != null and category != \"\"'> AND tool_category = #{category}</if>"
            + " <if test='agentName != null and agentName != \"\"'> AND agent_name = #{agentName}</if>"
            + " GROUP BY tool_name, tool_category, resource_name"
            + " ORDER BY calls DESC, toolName ASC LIMIT 100</script>")
    List<AnalyticsRows.ToolRow> tools(
            @Param("fromMs") long fromMs,
            @Param("toMs") long toMs,
            @Param("category") String category,
            @Param("agentName") String agentName);

    @Select("<script>SELECT tool_category AS resourceType, agent_name AS agentName,"
            + " resource_name AS resourceName,"
            + " COALESCE(SUM(CASE WHEN status IN ('LOADED', 'CONNECTED') THEN 1 ELSE 0 END), 0) AS loads,"
            + " COALESCE(SUM(CASE WHEN status NOT IN ('LOADED', 'CONNECTED') THEN 1 ELSE 0 END), 0) AS calls,"
            + " MAX(occurred_at_ms) AS lastUsedAtMs"
            + " FROM md_tool_call_fact"
            + " WHERE occurred_at_ms &gt;= #{fromMs} AND occurred_at_ms &lt; #{toMs}"
            + " AND tool_category IN ('SKILL', 'MCP')"
            + " <if test='agentName != null and agentName != \"\"'> AND agent_name = #{agentName}</if>"
            + " GROUP BY tool_category, agent_name, resource_name"
            + " ORDER BY calls DESC, loads DESC, resourceName ASC LIMIT 100</script>")
    List<AnalyticsRows.ResourceRow> resources(
            @Param("fromMs") long fromMs,
            @Param("toMs") long toMs,
            @Param("agentName") String agentName);

    @Delete("DELETE FROM md_tool_call_fact WHERE occurred_at_ms < #{beforeMs}")
    int deleteBefore(@Param("beforeMs") long beforeMs);
}

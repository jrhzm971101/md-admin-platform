package com.md.agentplatform.server.analytics.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.md.agentplatform.server.analytics.AnalyticsRows;
import com.md.agentplatform.server.analytics.entity.AuditLogEntity;
import org.apache.ibatis.annotations.Delete;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;

import java.util.List;

/** 平台操作审计。 */
@Mapper
public interface AuditLogMapper extends BaseMapper<AuditLogEntity> {

    @Select("<script>SELECT COUNT(*) FROM md_audit_log WHERE occurred_at_ms &gt;= #{fromMs}"
            + " AND occurred_at_ms &lt; #{toMs}"
            + " <if test='actor != null and actor != \"\"'> AND actor = #{actor}</if>"
            + " <if test='resourceType != null and resourceType != \"\"'> AND resource_type = #{resourceType}</if>"
            + " <if test='action != null and action != \"\"'> AND action = #{action}</if>"
            + " <if test='status != null and status != \"\"'> AND status = #{status}</if>"
            + "</script>")
    long countPage(
            @Param("fromMs") long fromMs,
            @Param("toMs") long toMs,
            @Param("actor") String actor,
            @Param("resourceType") String resourceType,
            @Param("action") String action,
            @Param("status") String status);

    @Select("<script>SELECT event_id AS eventId, request_id AS requestId, trace_id AS traceId,"
            + " actor, resource_type AS resourceType, resource_key AS resourceKey, action,"
            + " http_method AS httpMethod, path, status, http_status AS httpStatus,"
            + " duration_ms AS durationMs, client_ip AS clientIp, detail, occurred_at_ms AS occurredAtMs"
            + " FROM md_audit_log WHERE occurred_at_ms &gt;= #{fromMs}"
            + " AND occurred_at_ms &lt; #{toMs}"
            + " <if test='actor != null and actor != \"\"'> AND actor = #{actor}</if>"
            + " <if test='resourceType != null and resourceType != \"\"'> AND resource_type = #{resourceType}</if>"
            + " <if test='action != null and action != \"\"'> AND action = #{action}</if>"
            + " <if test='status != null and status != \"\"'> AND status = #{status}</if>"
            + " ORDER BY occurred_at_ms DESC LIMIT #{size} OFFSET #{offset}</script>")
    List<AnalyticsRows.AuditRow> page(
            @Param("fromMs") long fromMs,
            @Param("toMs") long toMs,
            @Param("actor") String actor,
            @Param("resourceType") String resourceType,
            @Param("action") String action,
            @Param("status") String status,
            @Param("offset") int offset,
            @Param("size") int size);

    @Delete("DELETE FROM md_audit_log WHERE occurred_at_ms < #{beforeMs}")
    int deleteBefore(@Param("beforeMs") long beforeMs);
}

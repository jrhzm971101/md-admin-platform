package com.md.agentplatform.server.analytics.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Getter;
import lombok.Setter;

/** 平台控制面操作审计。 */
@Getter
@Setter
@TableName("md_audit_log")
public class AuditLogEntity {

    @TableId(value = "event_id", type = IdType.INPUT)
    private String eventId;

    private String requestId;
    private String traceId;
    private String actor;
    private String resourceType;
    private String resourceKey;
    private String action;
    private String httpMethod;
    private String path;
    private String status;
    private Integer httpStatus;
    private long durationMs;
    private String clientIp;
    private String detail;
    private long occurredAtMs;
}

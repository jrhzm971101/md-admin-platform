package com.md.agentplatform.server.analytics.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Getter;
import lombok.Setter;

/** 一次工具/Skill/MCP 资源使用一行。 */
@Getter
@Setter
@TableName("md_tool_call_fact")
public class ToolCallFactEntity {

    @TableId(value = "id", type = IdType.AUTO)
    private Long id;

    private String callId;
    private String requestId;
    private String traceId;
    private String runId;
    private String agentName;
    private String userId;
    private String source;
    private String toolName;
    private String toolCategory;
    private String resourceName;
    private long durationMs;
    private String status;
    private String errorCode;
    private long occurredAtMs;
}

package com.md.agentplatform.server.analytics.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Getter;
import lombok.Setter;

/** 一次模型请求一行；只追加、不在查询时按当前模型配置重新解释。 */
@Getter
@Setter
@TableName("md_model_call_fact")
public class ModelCallFactEntity {

    @TableId(value = "id", type = IdType.AUTO)
    private Long id;

    private String callId;
    private String requestId;
    private String traceId;
    private String runId;
    private String parentRunId;
    private long occurredAtMs;
    private String provider;
    private String modelKey;
    private String modelName;
    private String operationType;
    private String agentName;
    private String userId;
    private String source;
    private int inputTokens;
    private int cachedTokens;
    private int cacheCreationTokens;
    private int outputTokens;
    private int reasoningTokens;
    private int toolPromptTokens;
    private int totalTokens;
    private long latencyMs;
    private long upstreamDurationMs;
    private String status;
    private String errorCode;
}

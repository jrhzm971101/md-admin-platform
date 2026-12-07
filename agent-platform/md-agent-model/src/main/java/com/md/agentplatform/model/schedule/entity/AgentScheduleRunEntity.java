package com.md.agentplatform.model.schedule.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Getter;
import lombok.Setter;

/** 定时任务的一次触发记录。 */
@Getter
@Setter
@TableName("md_agent_schedule_run")
public class AgentScheduleRunEntity {

    @TableId(value = "schedule_run_id", type = IdType.INPUT)
    private String scheduleRunId;

    private String scheduleKey;

    private String agentName;

    /** 与 md_agent_run.run_id / 执行链路页面关联。 */
    private String traceRunId;

    /** SCHEDULED | MANUAL。 */
    private String triggerType;

    private Long scheduledFireAtMs;

    private Long startedAtMs;

    private Long endedAtMs;

    private Long durationMs;

    /** RUNNING | SUCCEEDED | FAILED | SKIPPED | TIMEOUT | CANCELLED | ORPHANED。 */
    private String status;

    private String userId;

    private String sessionId;

    private String errorCode;

    private String errorMessage;

    private String outputPreview;

    /** SKIP 并发策略下的活动锁；PARALLEL 策略必须为 null，避免唯一键冲突。 */
    private String activeLockKey;

    private Long createdAtMs;
}

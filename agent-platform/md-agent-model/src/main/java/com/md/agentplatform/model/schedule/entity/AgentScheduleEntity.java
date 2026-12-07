package com.md.agentplatform.model.schedule.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Getter;
import lombok.Setter;

/**
 * 定时任务定义。
 *
 * <p>数据库是任务定义的唯一事实源。Quartz 只保存 Job/Trigger 和执行状态，
 * 不能保存平台的 Agent 对象、工具或 Prompt。每次触发时
 * {@code PlatformAgentQuartzJob} 都按 {@code schedule_key} 重新读取本行。
 */
@Getter
@Setter
@TableName("md_agent_schedule")
public class AgentScheduleEntity {

    @TableId(value = "schedule_key", type = IdType.INPUT)
    private String scheduleKey;

    private String displayName;

    private String description;

    private String agentName;

    /** 引用 md_prompt.prompt_key；与 taskText 二选一。 */
    private String promptKey;

    /** 对话创建任务时的内联指令；与 promptKey 二选一。 */
    private String taskText;

    /** CRON | FIXED_RATE | FIXED_DELAY。 */
    private String scheduleMode;

    private String cronExpression;

    private Long fixedRateMs;

    private Long fixedDelayMs;

    private Long initialDelayMs;

    private String zoneId;

    /** DO_NOTHING | FIRE_ONCE。 */
    private String misfirePolicy;

    /** SKIP | PARALLEL。 */
    private String concurrencyPolicy;

    /** PER_RUN | SAME_DAY | STABLE。 */
    private String sessionPolicy;

    private Long runTimeoutMs;

    /** DISABLED | ENABLED | PAUSED | SYNC_ERROR。 */
    private String state;

    private String syncError;

    private Long nextFireAtMs;

    private Long lastRunAtMs;

    private String lastRunStatus;

    private String lastScheduleRunId;

    private String createdBy;

    private String updatedBy;

    private Long createdAtMs;

    private Long updatedAtMs;
}

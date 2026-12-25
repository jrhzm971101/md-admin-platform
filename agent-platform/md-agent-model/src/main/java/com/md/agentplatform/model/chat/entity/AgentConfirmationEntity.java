package com.md.agentplatform.model.chat.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import com.baomidou.mybatisplus.annotation.Version;
import lombok.Getter;
import lombok.Setter;

/** {@code md_agent_confirmation} 行模型：待审批工具调用工单。 */
@Getter
@Setter
@TableName("md_agent_confirmation")
public class AgentConfirmationEntity {

    @TableId(value = "confirmation_id", type = IdType.INPUT)
    private String confirmationId;

    private String runId;
    /** 一次用户发言的稳定 Turn；工具确认后恢复的新 run 仍沿用这个值。 */
    private String turnId;
    private String agentName;
    private String userId;
    private String sessionId;
    /** 非空时表示这是子 Agent 的确认，恢复目标是子 Agent 会话而不是父会话。 */
    private String targetAgentName;
    private String targetSessionId;
    private String replyId;
    private String approvalMode;
    private String toolCallsJson;
    private String status;
    private Long createdAtMs;
    private Long expiresAtMs;
    private Long consumedAtMs;
    private String consumedBy;
    private String consumeMode;
    /** APPROVED / REJECTED / PARTIAL；未处理时为 null。 */
    private String decision;
    /** 逐条工具决定的不可变快照。 */
    private String decisionJson;
    private String decisionNote;
    /** NOT_STARTED / SCHEDULED / RUNNING / COMPLETED / WAITING_APPROVAL / FAILED / CANCELLED */
    private String resumeStatus;
    private String resumeError;
    private Long resumeStartedAtMs;
    private Long resumeCompletedAtMs;

    @Version
    private Long version;
}

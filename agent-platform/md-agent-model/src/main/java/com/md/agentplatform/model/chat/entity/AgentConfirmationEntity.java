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
    private String agentName;
    private String userId;
    private String sessionId;
    private String replyId;
    private String approvalMode;
    private String toolCallsJson;
    private String status;
    private Long createdAtMs;
    private Long expiresAtMs;
    private Long consumedAtMs;
    private String consumedBy;
    private String consumeMode;

    @Version
    private Long version;
}

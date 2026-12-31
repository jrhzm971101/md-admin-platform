package com.md.agentplatform.server.chat;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.md.agentplatform.model.chat.entity.AgentConfirmationEntity;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;
import org.apache.ibatis.annotations.Update;

import java.util.List;

@Mapper
public interface PendingConfirmationMapper extends BaseMapper<AgentConfirmationEntity> {

    @Update("""
            UPDATE md_agent_confirmation
               SET status = 'EXPIRED',
                   version = version + 1
             WHERE status = 'PENDING'
               AND expires_at_ms < #{nowMs}
            """)
    int expireAll(@Param("nowMs") long nowMs);

    @Update("""
            UPDATE md_agent_confirmation
               SET status = 'EXPIRED',
                   version = version + 1
             WHERE confirmation_id = #{confirmationId}
               AND status = 'PENDING'
               AND expires_at_ms < #{nowMs}
            """)
    int expireOne(@Param("confirmationId") String confirmationId, @Param("nowMs") long nowMs);

    @Update("""
            UPDATE md_agent_confirmation
               SET status = 'EXPIRED',
                   version = version + 1
             WHERE run_id = #{runId}
               AND status = 'PENDING'
               AND target_agent_name IS NULL
            """)
    int expirePendingByRun(@Param("runId") String runId);

    @Update("""
            UPDATE md_agent_confirmation
               SET status = 'EXPIRED',
                   version = version + 1
             WHERE run_id = #{runId}
               AND status = 'PENDING'
            """)
    int expirePendingTreeByRun(@Param("runId") String runId);

    @Select("""
            SELECT *
              FROM md_agent_confirmation
             WHERE status = 'PENDING'
               AND expires_at_ms >= #{nowMs}
             ORDER BY created_at_ms ASC, confirmation_id ASC
            """)
    List<AgentConfirmationEntity> findPending(@Param("nowMs") long nowMs);

    @Select("""
            SELECT *
              FROM md_agent_confirmation
             WHERE reply_id = #{replyId}
               AND status = 'PENDING'
               AND expires_at_ms >= #{nowMs}
             ORDER BY created_at_ms DESC, confirmation_id DESC
             LIMIT 1
            """)
    AgentConfirmationEntity findPendingByReplyId(
            @Param("replyId") String replyId,
            @Param("nowMs") long nowMs);

    @Select("""
            SELECT *
              FROM md_agent_confirmation
             ORDER BY created_at_ms DESC, confirmation_id DESC
             LIMIT #{limit}
            """)
    List<AgentConfirmationEntity> findRecent(@Param("limit") int limit);

    @Select("""
            SELECT *
              FROM md_agent_confirmation
             WHERE approval_mode = #{approvalMode}
             ORDER BY created_at_ms DESC, confirmation_id DESC
             LIMIT #{limit}
            """)
    List<AgentConfirmationEntity> findRecentByApprovalMode(
            @Param("approvalMode") String approvalMode,
            @Param("limit") int limit);

    @Update("""
            UPDATE md_agent_confirmation
               SET status = 'CONSUMED',
                   consumed_at_ms = #{nowMs},
                   consumed_by = #{consumedBy},
                   consume_mode = #{consumeMode},
                   decision = #{decision},
                   decision_json = #{decisionJson},
                   decision_note = #{decisionNote},
                   resume_status = 'SCHEDULED',
                   resume_error = NULL,
                   version = version + 1
             WHERE confirmation_id = #{confirmationId}
               AND status = 'PENDING'
               AND expires_at_ms >= #{nowMs}
            """)
    int consume(
            @Param("confirmationId") String confirmationId,
            @Param("nowMs") long nowMs,
            @Param("consumedBy") String consumedBy,
            @Param("consumeMode") String consumeMode,
            @Param("decision") String decision,
            @Param("decisionJson") String decisionJson,
            @Param("decisionNote") String decisionNote);

    @Update("""
            UPDATE md_agent_confirmation
               SET resume_status = 'RUNNING',
                   resume_started_at_ms = COALESCE(resume_started_at_ms, #{nowMs}),
                   version = version + 1
             WHERE confirmation_id = #{confirmationId}
               AND status = 'CONSUMED'
               AND resume_status = 'SCHEDULED'
            """)
    int markResumeRunning(
            @Param("confirmationId") String confirmationId,
            @Param("nowMs") long nowMs);

    @Update("""
            UPDATE md_agent_confirmation
               SET resume_status = #{resumeStatus},
                   resume_error = NULL,
                   resume_completed_at_ms = #{nowMs},
                   version = version + 1
             WHERE confirmation_id = #{confirmationId}
               AND status = 'CONSUMED'
               AND resume_status IN ('SCHEDULED', 'RUNNING')
            """)
    int markResumeCompleted(
            @Param("confirmationId") String confirmationId,
            @Param("resumeStatus") String resumeStatus,
            @Param("nowMs") long nowMs);

    @Update("""
            UPDATE md_agent_confirmation
               SET resume_status = 'FAILED',
                   resume_error = #{resumeError},
                   resume_started_at_ms = COALESCE(resume_started_at_ms, #{nowMs}),
                   resume_completed_at_ms = #{nowMs},
                   version = version + 1
             WHERE confirmation_id = #{confirmationId}
               AND status = 'CONSUMED'
               AND resume_status IN ('SCHEDULED', 'RUNNING')
            """)
    int markResumeFailed(
            @Param("confirmationId") String confirmationId,
            @Param("resumeError") String resumeError,
            @Param("nowMs") long nowMs);
}

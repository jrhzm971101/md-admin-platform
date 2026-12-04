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

    @Select("""
            SELECT *
              FROM md_agent_confirmation
             WHERE status = 'PENDING'
               AND expires_at_ms >= #{nowMs}
             ORDER BY created_at_ms ASC
            """)
    List<AgentConfirmationEntity> findPending(@Param("nowMs") long nowMs);

    @Update("""
            UPDATE md_agent_confirmation
               SET status = 'CONSUMED',
                   consumed_at_ms = #{nowMs},
                   consumed_by = #{consumedBy},
                   consume_mode = #{consumeMode},
                   version = version + 1
             WHERE confirmation_id = #{confirmationId}
               AND status = 'PENDING'
               AND expires_at_ms >= #{nowMs}
            """)
    int consume(
            @Param("confirmationId") String confirmationId,
            @Param("nowMs") long nowMs,
            @Param("consumedBy") String consumedBy,
            @Param("consumeMode") String consumeMode);
}

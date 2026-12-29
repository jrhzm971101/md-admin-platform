package com.md.agentplatform.server.runtime;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.md.agentplatform.model.runtime.entity.AgentRunExecutionEntity;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;
import org.apache.ibatis.annotations.Update;

/**
 * {@code md_agent_run_execution} 的数据访问入口。
 */
@Mapper
public interface AgentRunExecutionMapper extends BaseMapper<AgentRunExecutionEntity> {

    String COLUMNS = """
            run_id AS runId,
            agent_name AS agentName,
            user_id AS userId,
            session_id AS sessionId,
            session_hash AS sessionHash,
            active_session_key AS activeSessionKey,
            owner_instance AS ownerInstance,
            status AS status,
            definition_revision AS definitionRevision,
            lease_expires_at_ms AS leaseExpiresAtMs,
            heartbeat_at_ms AS heartbeatAtMs,
            cancel_requested_at_ms AS cancelRequestedAtMs,
            cancel_requested_by AS cancelRequestedBy,
            status_reason AS statusReason,
            error_code AS errorCode,
            error_message AS errorMessage,
            started_at_ms AS startedAtMs,
            ended_at_ms AS endedAtMs,
            updated_at_ms AS updatedAtMs,
            version AS version
            """;

    @Select("SELECT " + COLUMNS + " FROM md_agent_run_execution "
            + "WHERE active_session_key = #{activeSessionKey} LIMIT 1")
    AgentRunExecutionEntity findActiveBySessionKey(@Param("activeSessionKey") String activeSessionKey);

    /**
     * 记录取消请求。终态和已经记录过取消请求的 run 不重复写入。
     */
    @Update("""
            UPDATE md_agent_run_execution
               SET status = 'CANCEL_REQUESTED',
                   cancel_requested_at_ms = #{nowMs},
                   cancel_requested_by = #{requestedBy},
                   status_reason = #{reason},
                   updated_at_ms = #{nowMs},
                   version = version + 1
             WHERE run_id = #{runId}
               AND active_session_key IS NOT NULL
               AND status IN ('RUNNING', 'WAITING_APPROVAL')
            """)
    int requestCancel(@Param("runId") String runId,
                      @Param("requestedBy") String requestedBy,
                      @Param("reason") String reason,
                      @Param("nowMs") long nowMs);

    /**
     * owner 续租。返回 0 表示执行已结束、owner 已变化或活跃会话键已被清空。
     */
    @Update("""
            UPDATE md_agent_run_execution
               SET heartbeat_at_ms = #{nowMs},
                   lease_expires_at_ms = #{leaseExpiresAtMs},
                   updated_at_ms = #{nowMs},
                   version = version + 1
             WHERE run_id = #{runId}
               AND owner_instance = #{ownerInstance}
               AND active_session_key IS NOT NULL
            """)
    int renewLease(@Param("runId") String runId,
                   @Param("ownerInstance") String ownerInstance,
                   @Param("nowMs") long nowMs,
                   @Param("leaseExpiresAtMs") long leaseExpiresAtMs);

    /**
     * 用乐观锁写入终态。
     *
     * <p>显式列出 {@code active_session_key / lease_expires_at_ms}，因为终态必须把它们写成
     * {@code NULL}；MyBatis-Plus 默认的 updateById 会忽略 null 字段，不能用于这里。
     */
    @Update("""
            UPDATE md_agent_run_execution
               SET status = #{status},
                   owner_instance = #{ownerInstance},
                   active_session_key = #{activeSessionKey},
                   lease_expires_at_ms = #{leaseExpiresAtMs},
                   heartbeat_at_ms = #{heartbeatAtMs},
                   cancel_requested_at_ms = #{cancelRequestedAtMs},
                   cancel_requested_by = #{cancelRequestedBy},
                   status_reason = #{statusReason},
                   error_code = #{errorCode},
                   error_message = #{errorMessage},
                   ended_at_ms = #{endedAtMs},
                   updated_at_ms = #{updatedAtMs},
                   version = version + 1
             WHERE run_id = #{runId}
               AND owner_instance = #{ownerInstance}
               AND active_session_key IS NOT NULL
               AND version = #{version}
            """)
    int updateTransition(AgentRunExecutionEntity execution);

    /**
     * 审批通过后原地恢复等待中的 run。这里允许 owner 变化，因为审批请求可能落在另一个实例；
     * 乐观锁 version 保证并发审批只有一个恢复者。
     */
    @Update("""
            UPDATE md_agent_run_execution
               SET status = 'RUNNING',
                   owner_instance = #{ownerInstance},
                   lease_expires_at_ms = #{leaseExpiresAtMs},
                   heartbeat_at_ms = #{heartbeatAtMs},
                   status_reason = NULL,
                   updated_at_ms = #{updatedAtMs},
                   version = version + 1
             WHERE run_id = #{runId}
               AND status = 'WAITING_APPROVAL'
               AND active_session_key IS NOT NULL
               AND version = #{version}
            """)
    int resumeWaiting(AgentRunExecutionEntity execution);

    /**
     * 原子回收过期租约。
     *
     * <p>只有租约已经过期时才能成功；如果 owner 恰好完成续租，本语句返回 0，
     * 新请求随后仍会撞活跃键，从而按“会话正在执行”处理。
     */
    @Update("""
            UPDATE md_agent_run_execution
               SET status = #{terminalStatus},
                   active_session_key = NULL,
                   lease_expires_at_ms = NULL,
                   ended_at_ms = #{nowMs},
                   updated_at_ms = #{nowMs},
                   status_reason = #{reason},
                   version = version + 1
             WHERE run_id = #{runId}
               AND active_session_key = #{activeSessionKey}
               AND status IN ('RUNNING', 'WAITING_APPROVAL', 'CANCEL_REQUESTED')
               AND lease_expires_at_ms IS NOT NULL
               AND lease_expires_at_ms <= #{nowMs}
            """)
    int expireLease(@Param("runId") String runId,
                    @Param("activeSessionKey") String activeSessionKey,
                    @Param("terminalStatus") String terminalStatus,
                    @Param("reason") String reason,
                    @Param("nowMs") long nowMs);
}

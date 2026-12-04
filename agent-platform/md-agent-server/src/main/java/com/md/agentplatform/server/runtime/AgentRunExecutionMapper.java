package com.md.agentplatform.server.runtime;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.md.agentplatform.model.runtime.entity.AgentRunExecutionEntity;
import org.apache.ibatis.annotations.Mapper;

/**
 * {@code md_agent_run_execution} 的数据访问入口。
 *
 * <p>租约抢占、心跳和状态条件更新将在第二步 RunCoordinator 中通过明确 SQL 接入；
 * 本步先把表、实体、状态机和 Mapper 固定下来。
 */
@Mapper
public interface AgentRunExecutionMapper extends BaseMapper<AgentRunExecutionEntity> {
}

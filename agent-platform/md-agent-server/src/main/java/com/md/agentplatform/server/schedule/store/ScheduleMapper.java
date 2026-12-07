package com.md.agentplatform.server.schedule.store;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.md.agentplatform.model.schedule.entity.AgentScheduleEntity;
import org.apache.ibatis.annotations.Mapper;

@Mapper
public interface ScheduleMapper extends BaseMapper<AgentScheduleEntity> {
}

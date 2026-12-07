package com.md.agentplatform.server.schedule.store;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.md.agentplatform.model.schedule.entity.AgentScheduleRunEntity;
import org.apache.ibatis.annotations.Mapper;

@Mapper
public interface ScheduleRunMapper extends BaseMapper<AgentScheduleRunEntity> {
}

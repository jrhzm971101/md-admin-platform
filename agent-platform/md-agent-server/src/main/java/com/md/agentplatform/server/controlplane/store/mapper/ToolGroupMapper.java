package com.md.agentplatform.server.controlplane.store.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.md.agentplatform.model.toolgroup.entity.ToolGroupEntity;
import org.apache.ibatis.annotations.Mapper;

@Mapper
public interface ToolGroupMapper extends BaseMapper<ToolGroupEntity> {
}

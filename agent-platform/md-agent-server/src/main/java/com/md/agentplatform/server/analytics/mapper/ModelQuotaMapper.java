package com.md.agentplatform.server.analytics.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.md.agentplatform.server.analytics.entity.ModelQuotaEntity;
import org.apache.ibatis.annotations.Mapper;

/** 模型配额与价格。 */
@Mapper
public interface ModelQuotaMapper extends BaseMapper<ModelQuotaEntity> {
}

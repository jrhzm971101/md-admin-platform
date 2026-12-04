package com.md.agentplatform.server.environment.store.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.md.agentplatform.model.environment.entity.EnvGroupKeyEntity;
import org.apache.ibatis.annotations.Mapper;

/** {@code md_env_group_key} 的 Mapper。理由同 {@link EnvironmentMapper}（无扩展方法）。 */
@Mapper
public interface EnvGroupKeyMapper extends BaseMapper<EnvGroupKeyEntity> {
}
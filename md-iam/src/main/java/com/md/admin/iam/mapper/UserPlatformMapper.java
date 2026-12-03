package com.md.admin.iam.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.md.admin.iam.model.entity.UserPlatformEntity;
import org.apache.ibatis.annotations.Insert;
import org.apache.ibatis.annotations.Param;

public interface UserPlatformMapper extends BaseMapper<UserPlatformEntity> {

    @Insert("""
            INSERT INTO user_platform(user_id, platform, role)
            VALUES (#{userId}, #{platform}, #{role})
            ON DUPLICATE KEY UPDATE role = VALUES(role), updated_at = CURRENT_TIMESTAMP
            """)
    int upsert(@Param("userId") Long userId,
               @Param("platform") String platform,
               @Param("role") String role);
}

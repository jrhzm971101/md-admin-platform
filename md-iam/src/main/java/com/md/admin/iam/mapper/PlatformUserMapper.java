package com.md.admin.iam.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.md.admin.iam.model.entity.PlatformUserEntity;
import org.apache.ibatis.annotations.Delete;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Update;

public interface PlatformUserMapper extends BaseMapper<PlatformUserEntity> {

    @Update("""
            UPDATE platform_user
            SET permission_version = permission_version + 1,
                updated_at = CURRENT_TIMESTAMP
            WHERE id = #{userId}
            """)
    int bumpPermissionVersion(@Param("userId") Long userId);

    @Delete("DELETE FROM user_identity WHERE user_id = #{userId}")
    int deleteIdentityBindings(@Param("userId") Long userId);
}

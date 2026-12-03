package com.md.admin.iam.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.md.admin.iam.mapper.projection.UserVersionRow;
import com.md.admin.iam.model.entity.PermissionEventEntity;
import org.apache.ibatis.annotations.Select;

import java.util.List;

public interface PermissionEventMapper extends BaseMapper<PermissionEventEntity> {

    @Select("""
            SELECT user_id, MAX(version) AS version
            FROM permission_event
            GROUP BY user_id
            """)
    List<UserVersionRow> currentVersions();
}

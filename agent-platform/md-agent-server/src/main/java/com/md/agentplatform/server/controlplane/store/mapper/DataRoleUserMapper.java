package com.md.agentplatform.server.controlplane.store.mapper;

import com.md.agentplatform.server.controlplane.store.entity.DataRoleUserEntity;
import org.apache.ibatis.annotations.Delete;
import org.apache.ibatis.annotations.Insert;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;

import java.util.Collection;
import java.util.List;

@Mapper
public interface DataRoleUserMapper {

    @Select("""
            SELECT role_key, user_id, created_at_ms, created_by
            FROM md_role_user
            WHERE role_key = #{roleKey}
            ORDER BY user_id
            """)
    List<DataRoleUserEntity> findByRoleKey(@Param("roleKey") String roleKey);

    @Select("""
            <script>
            SELECT role_key, user_id, created_at_ms, created_by
            FROM md_role_user
            WHERE role_key IN
            <foreach collection="roleKeys" item="key" open="(" separator="," close=")">
              #{key}
            </foreach>
            ORDER BY role_key, user_id
            </script>
            """)
    List<DataRoleUserEntity> findByRoleKeys(@Param("roleKeys") Collection<String> roleKeys);

    @Select("""
            SELECT ur.role_key
            FROM md_role_user ur
            JOIN md_role r ON r.role_key = ur.role_key
            WHERE ur.user_id = #{userId} AND r.enabled = 1
            ORDER BY ur.role_key
            """)
    List<String> enabledRoleKeysForUser(@Param("userId") long userId);

    @Insert("""
            INSERT INTO md_role_user(role_key, user_id, created_at_ms, created_by)
            VALUES(#{roleKey}, #{userId}, #{createdAtMs}, #{createdBy})
            """)
    int insert(DataRoleUserEntity binding);

    @Delete("DELETE FROM md_role_user WHERE role_key = #{roleKey}")
    int deleteByRoleKey(@Param("roleKey") String roleKey);
}

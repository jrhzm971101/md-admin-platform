package com.md.agentplatform.server.controlplane.store.mapper;

import com.md.agentplatform.server.controlplane.store.entity.DataRoleResourceEntity;
import org.apache.ibatis.annotations.Delete;
import org.apache.ibatis.annotations.Insert;
import org.apache.ibatis.annotations.Mapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;

import java.util.Collection;
import java.util.List;

@Mapper
public interface DataRoleResourceMapper {

    @Select("""
            SELECT role_key, resource_type, resource_key
            FROM md_role_permission
            WHERE role_key = #{roleKey}
            ORDER BY resource_type, resource_key
            """)
    List<DataRoleResourceEntity> findByRoleKey(@Param("roleKey") String roleKey);

    @Select("""
            <script>
            SELECT role_key, resource_type, resource_key
            FROM md_role_permission
            WHERE role_key IN
            <foreach collection="roleKeys" item="key" open="(" separator="," close=")">
              #{key}
            </foreach>
            ORDER BY role_key, resource_type, resource_key
            </script>
            """)
    List<DataRoleResourceEntity> findByRoleKeys(@Param("roleKeys") Collection<String> roleKeys);

    @Insert("""
            INSERT INTO md_role_permission(role_key, resource_type, resource_key)
            VALUES(#{roleKey}, #{resourceType}, #{resourceKey})
            """)
    int insert(DataRoleResourceEntity resource);

    @Delete("DELETE FROM md_role_permission WHERE role_key = #{roleKey}")
    int deleteByRoleKey(@Param("roleKey") String roleKey);

    @Select("""
            SELECT DISTINCT rp.resource_type, rp.resource_key
            FROM md_role_permission rp
            JOIN md_role_user ru ON ru.role_key = rp.role_key
            JOIN md_role r ON r.role_key = rp.role_key
            WHERE ru.user_id = #{userId} AND r.enabled = 1
            """)
    List<DataRoleResourceEntity> findGrantedToUser(@Param("userId") long userId);

    @Select("""
            SELECT COUNT(*)
            FROM md_role_permission rp
            JOIN md_role_user ru ON ru.role_key = rp.role_key
            JOIN md_role r ON r.role_key = rp.role_key
            WHERE ru.user_id = #{userId}
              AND r.enabled = 1
              AND rp.resource_type = #{resourceType}
              AND rp.resource_key = #{resourceKey}
            """)
    long countGrantedToUser(
            @Param("userId") long userId,
            @Param("resourceType") String resourceType,
            @Param("resourceKey") String resourceKey);
}

package com.md.admin.iam.mapper;

import com.md.admin.iam.mapper.projection.CodeRow;
import com.md.admin.iam.mapper.projection.MemberRow;
import com.md.admin.iam.model.entity.IamPermissionEntity;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;

import java.util.List;

public interface RbacQueryMapper {

    @Select("""
            SELECT u.id, u.username, u.display_name, u.role, u.status,
                   GROUP_CONCAT(DISTINCT r.code ORDER BY r.code SEPARATOR ',') AS role_codes,
                   GROUP_CONCAT(DISTINCT p.code ORDER BY p.code SEPARATOR ',') AS permission_codes
            FROM platform_user u
            JOIN user_platform up ON up.user_id = u.id AND up.platform = #{platform}
            LEFT JOIN user_role ur ON ur.user_id = u.id
            LEFT JOIN iam_role r ON r.id = ur.role_id AND r.platform = up.platform AND r.status = 1
            LEFT JOIN role_permission rp ON rp.role_id = r.id
            LEFT JOIN iam_permission p ON p.id = rp.permission_id AND p.status = 1
            GROUP BY u.id, u.username, u.display_name, u.role, u.status
            ORDER BY u.id
            """)
    List<MemberRow> listMembers(@Param("platform") String platform);

    @Select("""
            SELECT r.platform, r.code
            FROM user_role ur
            JOIN iam_role r ON r.id = ur.role_id AND r.status = 1
            WHERE ur.user_id = #{userId}
            ORDER BY r.platform, r.id
            """)
    List<CodeRow> roleCodesByUser(@Param("userId") Long userId);

    @Select("""
            SELECT p.platform, p.code
            FROM user_role ur
            JOIN iam_role r ON r.id = ur.role_id AND r.status = 1
            JOIN role_permission rp ON rp.role_id = r.id
            JOIN iam_permission p ON p.id = rp.permission_id AND p.status = 1
            WHERE ur.user_id = #{userId}
            ORDER BY p.platform, p.sort, p.code
            """)
    List<CodeRow> permissionCodesByUser(@Param("userId") Long userId);

    @Select("""
            SELECT p.*
            FROM role_permission rp
            JOIN iam_permission p ON p.id = rp.permission_id
            WHERE rp.role_id = #{roleId}
            ORDER BY p.sort, p.code
            """)
    List<IamPermissionEntity> permissionsOfRole(@Param("roleId") Long roleId);

    @Select("SELECT user_id FROM user_role WHERE role_id = #{roleId}")
    List<Long> userIdsByRole(@Param("roleId") Long roleId);

    @Select("""
            SELECT DISTINCT ur.user_id
            FROM role_permission rp
            JOIN user_role ur ON ur.role_id = rp.role_id
            WHERE rp.permission_id = #{permissionId}
            """)
    List<Long> userIdsByPermission(@Param("permissionId") Long permissionId);
}

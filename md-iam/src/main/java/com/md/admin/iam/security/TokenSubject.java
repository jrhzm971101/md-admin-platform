package com.md.admin.iam.security;

import java.util.List;
import java.util.Map;

/**
 * 签发 JWT 所需的身份快照。
 * 登录方式(密码/企微/飞书)只决定"如何得到它",签发逻辑与令牌形态完全一致。
 *
 * @param role          全局角色（SUPER_ADMIN/ADMIN/VIEWER），不随平台变
 * @param platformRoles 平台内角色 {平台编码: 角色}，来自 user_platform.role；
 *                      进票是为了让平台自己判"本平台内的角色"，
 *                      只靠全局 role 判不了"谁是数据平台的管理员"
 * @param platformRoleCodes 平台内多角色 {平台编码: [角色码]}
 * @param platformPermissions 平台内权限 {平台编码: [权限码]}
 */
public record TokenSubject(
        String userId,
        String username,
        String displayName,
        String role,
        List<String> platforms,
        Map<String, String> platformRoles,
        Map<String, List<String>> platformRoleCodes,
        Map<String, List<String>> platformPermissions,
        int permissionVersion,
        String authProvider) {
}

package com.md.admin.iam.service;

import com.md.admin.common.core.exception.BizException;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.dao.EmptyResultDataAccessException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;

import java.sql.Timestamp;
import java.time.LocalDateTime;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** 用户/身份/平台成员的持久化（JdbcTemplate，表见 .docs/db/md_iam.sql）。 */
@Service
public class UserService {

    private static final String COLUMNS =
            "id, username, password_hash, display_name, role, status, permission_version";

    private final JdbcTemplate jdbc;

    public UserService(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    public User findByUsername(String username) {
        if (username == null) {
            return null;
        }
        try {
            // 刻意不过滤 status：账号被禁用时要能走到"账号已禁用"那句提示，
            // 而不是含糊的"用户名或密码错误"（后者会让运维以为是自己记错了密码）。
            return jdbc.queryForObject(
                    "SELECT " + COLUMNS + " FROM platform_user WHERE username = ?",
                    UserService::mapUser, username);
        } catch (EmptyResultDataAccessException e) {
            return null;
        }
    }

    /** 按主键取用户：刷新票换票时要重新读一遍（角色/成员可能已经变了）。 */
    public User findById(Long id) {
        if (id == null) {
            return null;
        }
        try {
            return jdbc.queryForObject(
                    "SELECT " + COLUMNS + " FROM platform_user WHERE id = ?",
                    UserService::mapUser, id);
        } catch (EmptyResultDataAccessException e) {
            return null;
        }
    }

    private static User mapUser(java.sql.ResultSet rs, int rowNum) throws java.sql.SQLException {
        return new User(rs.getLong("id"), rs.getString("username"),
                rs.getString("password_hash"), rs.getString("display_name"),
                rs.getString("role"), rs.getInt("status"), rs.getInt("permission_version"));
    }

    public void create(String username, String passwordHash, String displayName, String role) {
        if (findByUsername(username) != null) {
            throw new BizException("用户名已存在: " + username);
        }
        try {
            jdbc.update("INSERT INTO platform_user(username, password_hash, display_name, role, status) "
                            + "VALUES (?,?,?,?,1)",
                    username, passwordHash, displayName, role);
        } catch (DataIntegrityViolationException e) {
            throw new BizException("用户名已存在: " + username);
        }
    }

    public List<UserView> listUsers() {
        return jdbc.query("SELECT " + COLUMNS + ", created_at FROM platform_user ORDER BY id",
                (rs, i) -> UserView.of(mapUser(rs, i), rs.getTimestamp("created_at").toLocalDateTime()));
    }

    public void touchLastLogin(Long id) {
        jdbc.update("UPDATE platform_user SET last_login_at = ? WHERE id = ?",
                Timestamp.valueOf(LocalDateTime.now()), id);
    }

    /**
     * 变更平台成员：先落成员关系，再把权限版本 +1 并记一条事件。
     *
     * <p>三步都很直白，但第三步（事件）不能省：下游是来问"每人当前的权限版本是多少"，
     * 只改版本号而不留事件，下游就永远不知道这个人的票该作废了。
     *
     * @return 变更后的 permission_version
     */
    public int setPlatformMembership(Long userId, String platform, String role) {
        jdbc.update("INSERT INTO user_platform(user_id, platform, role) VALUES (?,?,?) "
                        + "ON DUPLICATE KEY UPDATE role = VALUES(role)",
                userId, platform, role);
        int version = bumpPermissionVersion(userId);
        jdbc.update("INSERT INTO permission_event(user_id, version, changed_at) VALUES (?,?,?)",
                userId, version, Timestamp.valueOf(LocalDateTime.now()));
        return version;
    }

    /**
     * 这个用户在每个平台的**平台内角色**：{平台编码: 角色}。
     *
     * <p>以前这里只 select 了 platform 那一列，role 写了没人读 —— 于是票里只有"能进哪些平台"，
     * 没有"进去以后是什么角色"，ARCHITECTURE 里写的"平台内角色授权"根本落不了地。
     * 现在整份映射都进票（claim: platform_roles），由平台侧决定怎么用。
     *
     * <p>按平台编码排序，让同一份成员关系每次签出的票内容完全一致（便于比对与排查）。
     */
    public Map<String, String> platformRolesOf(Long userId) {
        return jdbc.query("SELECT platform, role FROM user_platform WHERE user_id = ? ORDER BY platform",
                rs -> {
                    Map<String, String> roles = new LinkedHashMap<>();
                    while (rs.next()) {
                        roles.put(rs.getString("platform"), rs.getString("role"));
                    }
                    return roles;
                }, userId);
    }

    private int bumpPermissionVersion(Long userId) {
        jdbc.update("UPDATE platform_user SET permission_version = permission_version + 1 WHERE id = ?", userId);
        Integer version = jdbc.queryForObject(
                "SELECT permission_version FROM platform_user WHERE id = ?", Integer.class, userId);
        return version == null ? 0 : version;
    }
}

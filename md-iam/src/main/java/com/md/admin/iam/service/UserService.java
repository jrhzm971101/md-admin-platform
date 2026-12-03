package com.md.admin.iam.service;

import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import com.md.admin.common.core.exception.BizException;
import com.md.admin.iam.mapper.PermissionEventMapper;
import com.md.admin.iam.mapper.PlatformUserMapper;
import com.md.admin.iam.mapper.RefreshTokenMapper;
import com.md.admin.iam.mapper.RevokedTokenMapper;
import com.md.admin.iam.mapper.UserRoleMapper;
import com.md.admin.iam.mapper.UserPlatformMapper;
import com.md.admin.iam.model.entity.PermissionEventEntity;
import com.md.admin.iam.model.entity.PlatformUserEntity;
import com.md.admin.iam.model.entity.RefreshTokenEntity;
import com.md.admin.iam.model.entity.RevokedTokenEntity;
import com.md.admin.iam.model.entity.UserRoleEntity;
import com.md.admin.iam.model.entity.UserPlatformEntity;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDateTime;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;

/** 用户/身份/平台成员的持久化。 */
@Service
public class UserService {

    private static final Set<String> GLOBAL_ROLES = Set.of("SUPER_ADMIN", "ADMIN", "VIEWER");
    private static final Pattern USERNAME = Pattern.compile("[A-Za-z0-9._-]{3,64}");

    private final PlatformUserMapper userMapper;
    private final UserPlatformMapper userPlatformMapper;
    private final PermissionEventMapper permissionEventMapper;
    private final UserRoleMapper userRoleMapper;
    private final RefreshTokenMapper refreshTokenMapper;
    private final RevokedTokenMapper revokedTokenMapper;

    public UserService(
            PlatformUserMapper userMapper,
            UserPlatformMapper userPlatformMapper,
            PermissionEventMapper permissionEventMapper,
            UserRoleMapper userRoleMapper,
            RefreshTokenMapper refreshTokenMapper,
            RevokedTokenMapper revokedTokenMapper) {
        this.userMapper = userMapper;
        this.userPlatformMapper = userPlatformMapper;
        this.permissionEventMapper = permissionEventMapper;
        this.userRoleMapper = userRoleMapper;
        this.refreshTokenMapper = refreshTokenMapper;
        this.revokedTokenMapper = revokedTokenMapper;
    }

    public User findByUsername(String username) {
        if (username == null) {
            return null;
        }
        PlatformUserEntity entity = userMapper.selectOne(Wrappers.<PlatformUserEntity>lambdaQuery()
                .eq(PlatformUserEntity::getUsername, username)
                .last("LIMIT 1"));
        return entity == null ? null : toUser(entity);
    }

    /** 按主键取用户：刷新票换票时要重新读一遍（角色/成员可能已经变了）。 */
    public User findById(Long id) {
        if (id == null) {
            return null;
        }
        PlatformUserEntity entity = userMapper.selectById(id);
        return entity == null ? null : toUser(entity);
    }

    public void create(String username, String passwordHash, String displayName, String role) {
        if (username == null || !USERNAME.matcher(username).matches()) {
            throw new BizException("用户名须为 3-64 位字母、数字或 ._-");
        }
        if (passwordHash == null || passwordHash.isBlank()) {
            throw new BizException("密码不能为空");
        }
        if (!GLOBAL_ROLES.contains(role)) {
            throw new BizException("全局角色非法: " + role);
        }
        if (findByUsername(username) != null) {
            throw new BizException("用户名已存在: " + username);
        }
        PlatformUserEntity entity = new PlatformUserEntity();
        entity.setUsername(username);
        entity.setPasswordHash(passwordHash);
        entity.setDisplayName(displayName);
        entity.setRole(role);
        entity.setStatus(1);
        entity.setPermissionVersion(1);
        try {
            userMapper.insert(entity);
        } catch (DataIntegrityViolationException e) {
            throw new BizException("用户名已存在: " + username);
        }
    }

    public List<UserView> listUsers() {
        return userMapper.selectList(Wrappers.<PlatformUserEntity>lambdaQuery()
                        .orderByAsc(PlatformUserEntity::getId))
                .stream()
                .map(entity -> UserView.of(toUser(entity), entity.getCreatedAt()))
                .toList();
    }

    @Transactional
    public UserView updateUser(Long id, String displayName, Integer status) {
        PlatformUserEntity current = userMapper.selectById(id);
        if (current == null) {
            throw new BizException("用户不存在: " + id);
        }
        String name = displayName == null || displayName.isBlank()
                ? current.getDisplayName() : displayName.trim();
        int nextStatus = status == null ? current.getStatus() : status == 0 ? 0 : 1;
        userMapper.update(null, Wrappers.<PlatformUserEntity>lambdaUpdate()
                .eq(PlatformUserEntity::getId, id)
                .set(PlatformUserEntity::getDisplayName, name)
                .set(PlatformUserEntity::getStatus, nextStatus)
                .set(PlatformUserEntity::getUpdatedAt, LocalDateTime.now()));
        if (nextStatus != current.getStatus()) {
            bumpPermissionVersion(id);
        }
        PlatformUserEntity updated = userMapper.selectById(id);
        if (updated == null) {
            throw new BizException("用户不存在: " + id);
        }
        return UserView.of(toUser(updated), updated.getCreatedAt());
    }

    @Transactional
    public void updatePassword(Long id, String passwordHash) {
        if (userMapper.selectById(id) == null) {
            throw new BizException("用户不存在: " + id);
        }
        userMapper.update(null, Wrappers.<PlatformUserEntity>lambdaUpdate()
                .eq(PlatformUserEntity::getId, id)
                .set(PlatformUserEntity::getPasswordHash, passwordHash)
                .set(PlatformUserEntity::getUpdatedAt, LocalDateTime.now()));
        bumpPermissionVersion(id);
    }

    public void touchLastLogin(Long id) {
        userMapper.update(null, Wrappers.<PlatformUserEntity>lambdaUpdate()
                .eq(PlatformUserEntity::getId, id)
                .set(PlatformUserEntity::getLastLoginAt, LocalDateTime.now())
                .set(PlatformUserEntity::getUpdatedAt, LocalDateTime.now()));
    }

    @Transactional
    public void deleteUser(Long id) {
        if (userMapper.selectById(id) == null) {
            throw new BizException("用户不存在: " + id);
        }
        userMapper.deleteIdentityBindings(id);
        userRoleMapper.delete(Wrappers.<UserRoleEntity>lambdaQuery()
                .eq(UserRoleEntity::getUserId, id));
        userPlatformMapper.delete(Wrappers.<UserPlatformEntity>lambdaQuery()
                .eq(UserPlatformEntity::getUserId, id));
        refreshTokenMapper.delete(Wrappers.<RefreshTokenEntity>lambdaQuery()
                .eq(RefreshTokenEntity::getUserId, id));
        revokedTokenMapper.delete(Wrappers.<RevokedTokenEntity>lambdaQuery()
                .eq(RevokedTokenEntity::getUserId, id));
        permissionEventMapper.delete(Wrappers.<PermissionEventEntity>lambdaQuery()
                .eq(PermissionEventEntity::getUserId, id));
        userMapper.deleteById(id);
    }

    /**
     * 这个用户在每个平台的平台内角色：{平台编码: 角色}。
     * 按平台编码排序，让同一份成员关系每次签出的票内容完全一致。
     */
    public Map<String, String> platformRolesOf(Long userId) {
        List<UserPlatformEntity> rows = userPlatformMapper.selectList(
                Wrappers.<UserPlatformEntity>lambdaQuery()
                        .eq(UserPlatformEntity::getUserId, userId)
                        .orderByAsc(UserPlatformEntity::getPlatform));
        Map<String, String> roles = new LinkedHashMap<>();
        for (UserPlatformEntity row : rows) {
            roles.put(row.getPlatform(), row.getRole());
        }
        return roles;
    }

    public int bumpPermissionVersion(Long userId) {
        userMapper.bumpPermissionVersion(userId);
        PlatformUserEntity user = userMapper.selectById(userId);
        if (user == null) {
            throw new BizException("用户不存在: " + userId);
        }
        Integer version = user.getPermissionVersion() == null ? 0 : user.getPermissionVersion();
        PermissionEventEntity event = new PermissionEventEntity();
        event.setUserId(userId);
        event.setVersion(version);
        event.setChangedAt(LocalDateTime.now());
        permissionEventMapper.insert(event);
        return version;
    }

    private static User toUser(PlatformUserEntity entity) {
        return new User(
                entity.getId(),
                entity.getUsername(),
                entity.getPasswordHash(),
                entity.getDisplayName(),
                entity.getRole(),
                entity.getStatus() == null ? 0 : entity.getStatus(),
                entity.getPermissionVersion() == null ? 0 : entity.getPermissionVersion());
    }

    public record UserRow(
            Long id,
            String username,
            String displayName,
            String globalRole,
            int status) {
    }
}

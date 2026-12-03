package com.md.admin.iam.service;

import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import com.md.admin.common.core.exception.BizException;
import com.md.admin.iam.mapper.IamPermissionMapper;
import com.md.admin.iam.mapper.IamRoleMapper;
import com.md.admin.iam.mapper.PlatformUserMapper;
import com.md.admin.iam.mapper.RbacQueryMapper;
import com.md.admin.iam.mapper.RolePermissionMapper;
import com.md.admin.iam.mapper.UserPlatformMapper;
import com.md.admin.iam.mapper.UserRoleMapper;
import com.md.admin.iam.mapper.projection.CodeRow;
import com.md.admin.iam.mapper.projection.MemberRow;
import com.md.admin.iam.model.entity.IamPermissionEntity;
import com.md.admin.iam.model.entity.IamRoleEntity;
import com.md.admin.iam.model.entity.PlatformUserEntity;
import com.md.admin.iam.model.entity.RolePermissionEntity;
import com.md.admin.iam.model.entity.UserPlatformEntity;
import com.md.admin.iam.model.entity.UserRoleEntity;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;

/** md-iam RBAC 数据访问与分配逻辑。 */
@Service
public class RbacService {

    private static final Pattern CODE = Pattern.compile("[A-Za-z0-9:_-]{1,128}");
    private static final Set<String> PLATFORMS = Set.of("agent", "data", "personnel");
    private static final Set<String> PERMISSION_TYPES = Set.of("menu", "button", "api");

    private final PlatformUserMapper userMapper;
    private final UserPlatformMapper userPlatformMapper;
    private final IamRoleMapper roleMapper;
    private final IamPermissionMapper permissionMapper;
    private final UserRoleMapper userRoleMapper;
    private final RolePermissionMapper rolePermissionMapper;
    private final RbacQueryMapper queryMapper;
    private final UserService userService;

    public RbacService(
            PlatformUserMapper userMapper,
            UserPlatformMapper userPlatformMapper,
            IamRoleMapper roleMapper,
            IamPermissionMapper permissionMapper,
            UserRoleMapper userRoleMapper,
            RolePermissionMapper rolePermissionMapper,
            RbacQueryMapper queryMapper,
            UserService userService) {
        this.userMapper = userMapper;
        this.userPlatformMapper = userPlatformMapper;
        this.roleMapper = roleMapper;
        this.permissionMapper = permissionMapper;
        this.userRoleMapper = userRoleMapper;
        this.rolePermissionMapper = rolePermissionMapper;
        this.queryMapper = queryMapper;
        this.userService = userService;
    }

    public List<RbacViews.PermissionView> listPermissions(String platform) {
        String normalized = normalizeOptionalPlatform(platform);
        return permissionMapper.selectList(Wrappers.<IamPermissionEntity>lambdaQuery()
                        .eq(normalized != null, IamPermissionEntity::getPlatform, normalized)
                        .orderByAsc(IamPermissionEntity::getPlatform)
                        .orderByAsc(IamPermissionEntity::getSort)
                        .orderByAsc(IamPermissionEntity::getCode))
                .stream()
                .map(RbacService::toPermissionView)
                .toList();
    }

    public List<RbacViews.RoleView> listRoles(String platform) {
        String normalized = normalizeOptionalPlatform(platform);
        return roleMapper.selectList(Wrappers.<IamRoleEntity>lambdaQuery()
                        .eq(normalized != null, IamRoleEntity::getPlatform, normalized)
                        .orderByAsc(IamRoleEntity::getPlatform)
                        .orderByAsc(IamRoleEntity::getId))
                .stream()
                .map(this::toRoleView)
                .toList();
    }

    public String rolePlatform(Long roleId) {
        return findRole(roleId).getPlatform();
    }

    public String permissionPlatform(Long permissionId) {
        return findPermission(permissionId).getPlatform();
    }

    public List<RbacViews.MemberView> listMembers(String platform) {
        String normalized = normalizePlatform(platform);
        return queryMapper.listMembers(normalized).stream()
                .map(this::toMemberView)
                .toList();
    }

    public RbacViews.AccessView userAccess(Long userId) {
        PlatformUserEntity user = userMapper.selectById(userId);
        if (user == null) {
            throw new BizException("用户不存在: " + userId);
        }
        return new RbacViews.AccessView(
                user.getId(),
                user.getUsername(),
                user.getDisplayName(),
                user.getRole(),
                user.getStatus(),
                platformsOf(userId),
                rolesByPlatform(userId),
                permissionsByPlatform(userId));
    }

    public Map<String, List<String>> roleCodesByPlatform(Long userId) {
        return groupCodes(queryMapper.roleCodesByUser(userId));
    }

    public Map<String, List<String>> permissionCodesByPlatform(Long userId) {
        return groupCodes(queryMapper.permissionCodesByUser(userId));
    }

    @Transactional
    public RbacViews.RoleView createRole(RbacViews.RoleUpsert input) {
        NormalizedRole role = normalizeRole(input, null);
        Long exists = roleMapper.selectCount(Wrappers.<IamRoleEntity>lambdaQuery()
                .eq(IamRoleEntity::getPlatform, role.platform())
                .eq(IamRoleEntity::getCode, role.code()));
        if (exists != null && exists > 0) {
            throw new BizException("角色已存在: " + role.platform() + "/" + role.code());
        }
        IamRoleEntity entity = new IamRoleEntity();
        entity.setPlatform(role.platform());
        entity.setCode(role.code());
        entity.setName(role.name());
        entity.setDescription(role.description());
        entity.setBuiltIn(0);
        entity.setStatus(role.status());
        roleMapper.insert(entity);
        replaceRolePermissions(entity.getId(), role.platform(), role.permissionIds());
        return toRoleView(entity);
    }

    @Transactional
    public RbacViews.RoleView updateRole(Long roleId, RbacViews.RoleUpsert input) {
        IamRoleEntity current = findRole(roleId);
        NormalizedRole role = normalizeRole(input, current);
        if (isBuiltIn(current) && role.status() == 0) {
            throw new BizException("内置角色不能禁用");
        }
        current.setName(role.name());
        current.setDescription(role.description());
        current.setStatus(role.status());
        current.setUpdatedAt(LocalDateTime.now());
        roleMapper.updateById(current);
        replaceRolePermissions(roleId, current.getPlatform(), role.permissionIds());
        bumpUsersForRole(roleId);
        return toRoleView(current);
    }

    @Transactional
    public void deleteRole(Long roleId) {
        IamRoleEntity current = findRole(roleId);
        if (isBuiltIn(current)) {
            throw new BizException("内置角色不能删除");
        }
        Long assigned = userRoleMapper.selectCount(Wrappers.<UserRoleEntity>lambdaQuery()
                .eq(UserRoleEntity::getRoleId, roleId));
        if (assigned != null && assigned > 0) {
            throw new BizException("角色仍分配给用户，不能删除");
        }
        rolePermissionMapper.delete(Wrappers.<RolePermissionEntity>lambdaQuery()
                .eq(RolePermissionEntity::getRoleId, roleId));
        roleMapper.deleteById(roleId);
    }

    @Transactional
    public RbacViews.PermissionView createPermission(RbacViews.PermissionUpsert input) {
        NormalizedPermission permission = normalizePermission(input, null);
        Long exists = permissionMapper.selectCount(Wrappers.<IamPermissionEntity>lambdaQuery()
                .eq(IamPermissionEntity::getPlatform, permission.platform())
                .eq(IamPermissionEntity::getCode, permission.code()));
        if (exists != null && exists > 0) {
            throw new BizException("权限已存在: " + permission.platform() + "/" + permission.code());
        }
        IamPermissionEntity entity = new IamPermissionEntity();
        entity.setPlatform(permission.platform());
        entity.setCode(permission.code());
        entity.setName(permission.name());
        entity.setType(permission.type());
        entity.setParentId(permission.parentId());
        entity.setSort(permission.sort());
        entity.setStatus(permission.status());
        entity.setBuiltIn(0);
        permissionMapper.insert(entity);
        return toPermissionView(entity);
    }

    @Transactional
    public RbacViews.PermissionView updatePermission(
            Long permissionId, RbacViews.PermissionUpsert input) {
        IamPermissionEntity current = findPermission(permissionId);
        NormalizedPermission permission = normalizePermission(input, current);
        if (isBuiltIn(current) && permission.status() == 0) {
            throw new BizException("内置权限不能禁用");
        }
        current.setName(permission.name());
        current.setType(permission.type());
        current.setParentId(permission.parentId());
        current.setSort(permission.sort());
        current.setStatus(permission.status());
        current.setUpdatedAt(LocalDateTime.now());
        permissionMapper.updateById(current);
        bumpUsersForPermission(permissionId);
        return toPermissionView(current);
    }

    @Transactional
    public void deletePermission(Long permissionId) {
        IamPermissionEntity current = findPermission(permissionId);
        if (isBuiltIn(current)) {
            throw new BizException("内置权限不能删除");
        }
        Long assigned = rolePermissionMapper.selectCount(Wrappers.<RolePermissionEntity>lambdaQuery()
                .eq(RolePermissionEntity::getPermissionId, permissionId));
        if (assigned != null && assigned > 0) {
            throw new BizException("权限仍被角色引用，不能删除");
        }
        permissionMapper.deleteById(permissionId);
    }

    @Transactional
    public RbacViews.AccessView grantMembership(
            Long userId, String platform, List<String> roleCodes) {
        String normalizedPlatform = normalizePlatform(platform);
        ensureUserExists(userId);
        List<IamRoleEntity> available = activeRoles(normalizedPlatform);
        Set<String> codes = normalizeRoleCodes(roleCodes);
        if (codes.isEmpty()) {
            codes.add(defaultRoleCode(normalizedPlatform));
        }
        validateRoleCodes(codes, available);
        userPlatformMapper.upsert(userId, normalizedPlatform, legacyRole(codes, available));
        replaceUserRoles(userId, normalizedPlatform, codes);
        userService.bumpPermissionVersion(userId);
        return userAccess(userId);
    }

    @Transactional
    public void removeMembership(Long userId, String platform) {
        String normalizedPlatform = normalizePlatform(platform);
        List<Long> roleIds = rolesOfPlatform(normalizedPlatform).stream()
                .map(IamRoleEntity::getId)
                .toList();
        if (!roleIds.isEmpty()) {
            userRoleMapper.delete(Wrappers.<UserRoleEntity>lambdaQuery()
                    .eq(UserRoleEntity::getUserId, userId)
                    .in(UserRoleEntity::getRoleId, roleIds));
        }
        int removed = userPlatformMapper.delete(Wrappers.<UserPlatformEntity>lambdaQuery()
                .eq(UserPlatformEntity::getUserId, userId)
                .eq(UserPlatformEntity::getPlatform, normalizedPlatform));
        if (removed == 0) {
            throw new BizException("用户不是该平台成员");
        }
        userService.bumpPermissionVersion(userId);
    }

    @Transactional
    public RbacViews.AccessView setUserRoles(Long userId, String platform, List<String> roleCodes) {
        String normalizedPlatform = normalizePlatform(platform);
        Long membership = userPlatformMapper.selectCount(Wrappers.<UserPlatformEntity>lambdaQuery()
                .eq(UserPlatformEntity::getUserId, userId)
                .eq(UserPlatformEntity::getPlatform, normalizedPlatform));
        if (membership == null || membership == 0) {
            throw new BizException("用户不是该平台成员: " + normalizedPlatform);
        }
        Set<String> codes = normalizeRoleCodes(roleCodes);
        List<IamRoleEntity> available = activeRoles(normalizedPlatform);
        validateRoleCodes(codes, available);
        replaceUserRoles(userId, normalizedPlatform, codes);
        userPlatformMapper.update(null, Wrappers.<UserPlatformEntity>lambdaUpdate()
                .eq(UserPlatformEntity::getUserId, userId)
                .eq(UserPlatformEntity::getPlatform, normalizedPlatform)
                .set(UserPlatformEntity::getRole, legacyRole(codes, available))
                .set(UserPlatformEntity::getUpdatedAt, LocalDateTime.now()));
        userService.bumpPermissionVersion(userId);
        return userAccess(userId);
    }

    private RbacViews.RoleView toRoleView(IamRoleEntity role) {
        List<RbacViews.PermissionView> permissions = queryMapper.permissionsOfRole(role.getId())
                .stream()
                .map(RbacService::toPermissionView)
                .toList();
        return new RbacViews.RoleView(
                role.getId(),
                role.getPlatform(),
                role.getCode(),
                role.getName(),
                role.getDescription(),
                isBuiltIn(role),
                role.getStatus(),
                permissions);
    }

    private RbacViews.MemberView toMemberView(MemberRow row) {
        return new RbacViews.MemberView(
                row.getId(),
                row.getUsername(),
                row.getDisplayName(),
                row.getRole(),
                row.getStatus(),
                splitCsv(row.getRoleCodes()),
                splitCsv(row.getPermissionCodes()));
    }

    private void replaceRolePermissions(Long roleId, String platform, List<Long> permissionIds) {
        Set<Long> requested = permissionIds == null ? Set.of() : new LinkedHashSet<>(permissionIds);
        if (!requested.isEmpty()) {
            Long count = permissionMapper.selectCount(Wrappers.<IamPermissionEntity>lambdaQuery()
                    .eq(IamPermissionEntity::getPlatform, platform)
                    .in(IamPermissionEntity::getId, requested));
            if (count == null || count != requested.size()) {
                throw new BizException("包含不属于该平台的权限");
            }
        }
        rolePermissionMapper.delete(Wrappers.<RolePermissionEntity>lambdaQuery()
                .eq(RolePermissionEntity::getRoleId, roleId));
        for (Long permissionId : requested) {
            RolePermissionEntity relation = new RolePermissionEntity();
            relation.setRoleId(roleId);
            relation.setPermissionId(permissionId);
            rolePermissionMapper.insert(relation);
        }
    }

    private void replaceUserRoles(Long userId, String platform, Set<String> codes) {
        List<IamRoleEntity> platformRoles = rolesOfPlatform(platform);
        List<Long> roleIds = platformRoles.stream()
                .map(IamRoleEntity::getId)
                .toList();
        if (!roleIds.isEmpty()) {
            userRoleMapper.delete(Wrappers.<UserRoleEntity>lambdaQuery()
                    .eq(UserRoleEntity::getUserId, userId)
                    .in(UserRoleEntity::getRoleId, roleIds));
        }
        for (IamRoleEntity role : platformRoles) {
            if (role.getStatus() == null || role.getStatus() != 1
                    || !codes.contains(role.getCode())) {
                continue;
            }
            UserRoleEntity relation = new UserRoleEntity();
            relation.setUserId(userId);
            relation.setRoleId(role.getId());
            userRoleMapper.insert(relation);
        }
    }

    private void bumpUsersForRole(Long roleId) {
        queryMapper.userIdsByRole(roleId).forEach(userService::bumpPermissionVersion);
    }

    private void bumpUsersForPermission(Long permissionId) {
        queryMapper.userIdsByPermission(permissionId).forEach(userService::bumpPermissionVersion);
    }

    private List<String> platformsOf(Long userId) {
        return userPlatformMapper.selectList(Wrappers.<UserPlatformEntity>lambdaQuery()
                        .eq(UserPlatformEntity::getUserId, userId)
                        .orderByAsc(UserPlatformEntity::getPlatform))
                .stream()
                .map(UserPlatformEntity::getPlatform)
                .toList();
    }

    private Map<String, List<String>> rolesByPlatform(Long userId) {
        return groupCodes(queryMapper.roleCodesByUser(userId));
    }

    private Map<String, List<String>> permissionsByPlatform(Long userId) {
        return groupCodes(queryMapper.permissionCodesByUser(userId));
    }

    private static Map<String, List<String>> groupCodes(List<CodeRow> rows) {
        Map<String, Collection<String>> grouped = new LinkedHashMap<>();
        for (CodeRow row : rows) {
            grouped.computeIfAbsent(row.getPlatform(), ignored -> new LinkedHashSet<>())
                    .add(row.getCode());
        }
        Map<String, List<String>> result = new LinkedHashMap<>();
        grouped.forEach((platform, values) -> result.put(platform, List.copyOf(values)));
        return result;
    }

    private IamRoleEntity findRole(Long roleId) {
        IamRoleEntity role = roleMapper.selectById(roleId);
        if (role == null) {
            throw new BizException("角色不存在: " + roleId);
        }
        return role;
    }

    private IamPermissionEntity findPermission(Long permissionId) {
        IamPermissionEntity permission = permissionMapper.selectById(permissionId);
        if (permission == null) {
            throw new BizException("权限不存在: " + permissionId);
        }
        return permission;
    }

    private NormalizedRole normalizeRole(RbacViews.RoleUpsert input, IamRoleEntity current) {
        if (input == null) {
            throw new BizException("角色请求体不能为空");
        }
        String requestedPlatform = trim(input.platform());
        String platform = current == null ? normalizePlatform(input.platform()) : current.getPlatform();
        if (current != null && requestedPlatform != null && !platform.equals(requestedPlatform)) {
            throw new BizException("角色所属平台不能修改");
        }
        String code = current == null ? trim(input.code()) : current.getCode();
        if (code == null || !CODE.matcher(code).matches()) {
            throw new BizException("角色编码非法");
        }
        String name = trim(input.name());
        if (name == null) {
            throw new BizException("角色名称不能为空");
        }
        return new NormalizedRole(
                platform,
                code,
                name,
                trim(input.description()),
                input.permissionIds() == null ? List.of() : List.copyOf(input.permissionIds()),
                input.enabled() == null || input.enabled() ? 1 : 0);
    }

    private NormalizedPermission normalizePermission(
            RbacViews.PermissionUpsert input, IamPermissionEntity current) {
        if (input == null) {
            throw new BizException("权限请求体不能为空");
        }
        String requestedPlatform = trim(input.platform());
        String platform = current == null ? normalizePlatform(input.platform()) : current.getPlatform();
        if (current != null && requestedPlatform != null && !platform.equals(requestedPlatform)) {
            throw new BizException("权限所属平台不能修改");
        }
        String code = current == null ? trim(input.code()) : current.getCode();
        if (code == null || !CODE.matcher(code).matches()) {
            throw new BizException("权限编码非法");
        }
        String name = trim(input.name());
        if (name == null) {
            throw new BizException("权限名称不能为空");
        }
        String type = trim(input.type());
        if (type == null || !PERMISSION_TYPES.contains(type)) {
            throw new BizException("权限类型必须是 menu、button 或 api");
        }
        return new NormalizedPermission(
                platform,
                code,
                name,
                type,
                input.parentId() == null || input.parentId() <= 0 ? 0L : input.parentId(),
                input.sort() == null ? 0 : input.sort(),
                input.enabled() == null || input.enabled() ? 1 : 0);
    }

    private void ensureUserExists(Long userId) {
        if (userMapper.selectById(userId) == null) {
            throw new BizException("用户不存在: " + userId);
        }
    }

    private List<IamRoleEntity> activeRoles(String platform) {
        return roleMapper.selectList(Wrappers.<IamRoleEntity>lambdaQuery()
                .eq(IamRoleEntity::getPlatform, platform)
                .eq(IamRoleEntity::getStatus, 1)
                .orderByAsc(IamRoleEntity::getId));
    }

    private List<IamRoleEntity> rolesOfPlatform(String platform) {
        return roleMapper.selectList(Wrappers.<IamRoleEntity>lambdaQuery()
                .eq(IamRoleEntity::getPlatform, platform)
                .orderByAsc(IamRoleEntity::getId));
    }

    private static Set<String> normalizeRoleCodes(List<String> roleCodes) {
        Set<String> codes = new LinkedHashSet<>();
        if (roleCodes != null) {
            for (String code : roleCodes) {
                if (code != null && !code.isBlank()) {
                    codes.add(code.trim());
                }
            }
        }
        return codes;
    }

    private static void validateRoleCodes(Set<String> codes, List<IamRoleEntity> available) {
        Set<String> known = available.stream()
                .map(IamRoleEntity::getCode)
                .collect(java.util.stream.Collectors.toSet());
        if (!known.containsAll(codes)) {
            throw new BizException("包含不存在或已禁用的角色");
        }
    }

    private static String legacyRole(Set<String> codes, List<IamRoleEntity> available) {
        return available.stream()
                .filter(role -> codes.contains(role.getCode()))
                .min(Comparator.comparingInt(role -> rolePriority(role.getCode())))
                .map(IamRoleEntity::getCode)
                .orElse("VIEWER");
    }

    private static String defaultRoleCode(String platform) {
        return switch (platform) {
            case "agent" -> "AGENT_USER";
            case "data" -> "DATA_VIEWER";
            case "personnel" -> "PERSONNEL_USER";
            default -> throw new BizException("平台没有默认角色: " + platform);
        };
    }

    private static String normalizePlatform(String platform) {
        String value = trim(platform);
        if (value == null || !PLATFORMS.contains(value)) {
            throw new BizException("平台编码非法: " + platform);
        }
        return value;
    }

    private static String normalizeOptionalPlatform(String platform) {
        String value = trim(platform);
        return value == null ? null : normalizePlatform(value);
    }

    private static RbacViews.PermissionView toPermissionView(IamPermissionEntity entity) {
        return new RbacViews.PermissionView(
                entity.getId(),
                entity.getPlatform(),
                entity.getCode(),
                entity.getName(),
                entity.getType(),
                entity.getParentId(),
                entity.getSort(),
                isBuiltIn(entity),
                entity.getStatus());
    }

    private static boolean isBuiltIn(IamRoleEntity entity) {
        return entity.getBuiltIn() != null && entity.getBuiltIn() == 1;
    }

    private static boolean isBuiltIn(IamPermissionEntity entity) {
        return entity.getBuiltIn() != null && entity.getBuiltIn() == 1;
    }

    private static List<String> splitCsv(String value) {
        if (value == null || value.isBlank()) {
            return List.of();
        }
        return java.util.Arrays.stream(value.split(","))
                .map(String::trim)
                .filter(item -> !item.isBlank())
                .distinct()
                .toList();
    }

    private static String trim(String value) {
        return value == null || value.isBlank() ? null : value.trim();
    }

    private static int rolePriority(String code) {
        if (code.endsWith("_ADMIN")) {
            return 0;
        }
        if (code.endsWith("_APPROVER")) {
            return 1;
        }
        if (code.endsWith("_OPERATOR")) {
            return 2;
        }
        return 3;
    }

    private record NormalizedRole(
            String platform,
            String code,
            String name,
            String description,
            List<Long> permissionIds,
            int status) {
    }

    private record NormalizedPermission(
            String platform,
            String code,
            String name,
            String type,
            Long parentId,
            int sort,
            int status) {
    }
}

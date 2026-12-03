package com.md.admin.iam.service;

import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import com.md.admin.iam.mapper.PermissionEventMapper;
import com.md.admin.iam.mapper.RevokedTokenMapper;
import com.md.admin.iam.model.entity.PermissionEventEntity;
import com.md.admin.iam.model.entity.RevokedTokenEntity;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;

import java.time.Instant;
import java.time.LocalDateTime;
import java.util.List;

/**
 * 访问票黑名单 + 权限变更事件，供网关拉取。
 */
@Service
public class TokenRevocationService {

    private static final Logger log = LoggerFactory.getLogger(TokenRevocationService.class);
    private static final int MAX_JTIS = 50_000;

    private final RevokedTokenMapper revokedTokenMapper;
    private final PermissionEventMapper permissionEventMapper;

    public TokenRevocationService(
            RevokedTokenMapper revokedTokenMapper,
            PermissionEventMapper permissionEventMapper) {
        this.revokedTokenMapper = revokedTokenMapper;
        this.permissionEventMapper = permissionEventMapper;
    }

    public record Snapshot(
            LocalDateTime pulledAt,
            List<String> revokedJtis,
            List<UserVersion> permissionChanges) {
    }

    public record UserVersion(String userId, int version) {
    }

    public void revoke(String jti, Long userId, Instant expiresAt, String reason) {
        if (jti == null || jti.isBlank() || expiresAt == null) {
            return;
        }
        LocalDateTime now = LocalDateTime.now();
        revokedTokenMapper.upsert(
                jti,
                userId,
                LocalDateTime.ofInstant(expiresAt, java.time.ZoneId.systemDefault()),
                reason,
                now);
        log.info("[md-iam] 访问票已作废 jti={} user={} 原因={}", jti, userId, reason);
    }

    public boolean isRevoked(String jti) {
        if (jti == null || jti.isBlank()) {
            return false;
        }
        Long count = revokedTokenMapper.selectCount(Wrappers.<RevokedTokenEntity>lambdaQuery()
                .eq(RevokedTokenEntity::getJti, jti));
        return count != null && count > 0;
    }

    public Snapshot snapshot() {
        LocalDateTime now = LocalDateTime.now();
        List<String> jtis = revokedTokenMapper.activeJtis(now, MAX_JTIS);
        if (jtis.size() >= MAX_JTIS) {
            log.error("[md-iam] 作废票快照撞到上限 {} 张，清理任务可能没在跑，网关会漏拦", MAX_JTIS);
        }
        List<UserVersion> changes = permissionEventMapper.currentVersions().stream()
                .map(row -> new UserVersion(String.valueOf(row.getUserId()), row.getVersion()))
                .toList();
        return new Snapshot(now, jtis, changes);
    }

    @Scheduled(fixedDelayString = "${md.iam.refresh.purge-ms:3600000}")
    public void purgeExpired() {
        LocalDateTime now = LocalDateTime.now();
        int jtis = revokedTokenMapper.delete(Wrappers.<RevokedTokenEntity>lambdaQuery()
                .lt(RevokedTokenEntity::getExpiresAt, now));
        int events = permissionEventMapper.delete(Wrappers.<PermissionEventEntity>lambdaQuery()
                .lt(PermissionEventEntity::getChangedAt, now.minusDays(1)));
        if (jtis > 0 || events > 0) {
            log.info("[md-iam] 清理黑名单 {} 行、权限事件 {} 行", jtis, events);
        }
    }
}

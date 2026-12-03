package com.md.admin.iam.service;

import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import com.md.admin.common.core.api.ResultCode;
import com.md.admin.common.core.exception.BizException;
import com.md.admin.iam.mapper.RefreshTokenMapper;
import com.md.admin.iam.model.entity.RefreshTokenEntity;
import com.md.admin.iam.security.JwtKeyStore;
import com.md.admin.iam.security.Tokens;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;

import java.time.Duration;
import java.time.LocalDateTime;
import java.util.List;

/**
 * 刷新票：签发、轮换、作废、重放检测。
 *
 * <p>库里只存刷新票的 SHA-256，明文只在签发那一刻给客户端一次。
 */
@Service
public class RefreshTokenService {

    private static final Logger log = LoggerFactory.getLogger(RefreshTokenService.class);
    private static final Duration PURGE_RETENTION = Duration.ofDays(1);

    private final RefreshTokenMapper refreshTokenMapper;
    private final JwtKeyStore keyStore;

    public RefreshTokenService(RefreshTokenMapper refreshTokenMapper, JwtKeyStore keyStore) {
        this.refreshTokenMapper = refreshTokenMapper;
        this.keyStore = keyStore;
    }

    public record Rotation(long userId, String authProvider, String refreshToken) {
    }

    /** 签发一张刷新票，返回明文（调用方负责放进响应体，别再落任何日志）。 */
    public String issue(Long userId, String authProvider) {
        String raw = Tokens.newOpaqueToken();
        RefreshTokenEntity token = new RefreshTokenEntity();
        token.setUserId(userId);
        token.setTokenHash(Tokens.sha256Hex(raw));
        token.setAuthProvider(authProvider);
        token.setIssuedAt(LocalDateTime.now());
        token.setExpiresAt(LocalDateTime.now().plusSeconds(keyStore.refreshTtlSeconds()));
        refreshTokenMapper.insert(token);
        return raw;
    }

    /**
     * 用旧票换一套新票。顺序必须先是抢占式作废旧票，再签发新票。
     */
    public Rotation rotate(String presented) {
        if (presented == null || presented.isBlank()) {
            throw new BizException(ResultCode.UNAUTHORIZED.code(), "缺少刷新票");
        }
        String presentedHash = Tokens.sha256Hex(presented);
        RefreshTokenEntity stored = find(presentedHash);
        if (stored == null) {
            throw new BizException(ResultCode.UNAUTHORIZED.code(), "刷新票无效，请重新登录");
        }
        if (stored.getRevokedAt() != null) {
            throw handleRevoked(stored);
        }
        LocalDateTime now = LocalDateTime.now();
        if (stored.getExpiresAt().isBefore(now)) {
            throw new BizException(ResultCode.UNAUTHORIZED.code(), "登录已过期，请重新登录");
        }

        int changed = refreshTokenMapper.update(null, Wrappers.<RefreshTokenEntity>lambdaUpdate()
                .eq(RefreshTokenEntity::getId, stored.getId())
                .isNull(RefreshTokenEntity::getRevokedAt)
                .set(RefreshTokenEntity::getRevokedAt, now)
                .set(RefreshTokenEntity::getRevokeReason, "rotate"));
        if (changed == 0) {
            throw handleRevoked(find(presentedHash));
        }

        String next = issue(stored.getUserId(), stored.getAuthProvider());
        RefreshTokenEntity replacement = new RefreshTokenEntity();
        replacement.setId(stored.getId());
        replacement.setReplacedByHash(Tokens.sha256Hex(next));
        refreshTokenMapper.updateById(replacement);
        return new Rotation(stored.getUserId(), stored.getAuthProvider(), next);
    }

    /** 登出：把这张刷新票作废。返回 false 表示它本来就已经作废/不存在。 */
    public boolean revoke(String presented, String reason) {
        if (presented == null || presented.isBlank()) {
            return false;
        }
        int changed = refreshTokenMapper.update(null, Wrappers.<RefreshTokenEntity>lambdaUpdate()
                .eq(RefreshTokenEntity::getTokenHash, Tokens.sha256Hex(presented))
                .isNull(RefreshTokenEntity::getRevokedAt)
                .set(RefreshTokenEntity::getRevokedAt, LocalDateTime.now())
                .set(RefreshTokenEntity::getRevokeReason, reason));
        return changed > 0;
    }

    /** "从所有设备登出"：作废该用户当前所有有效刷新票。 */
    public int revokeAllForUser(Long userId, String reason) {
        return refreshTokenMapper.update(null, Wrappers.<RefreshTokenEntity>lambdaUpdate()
                .eq(RefreshTokenEntity::getUserId, userId)
                .isNull(RefreshTokenEntity::getRevokedAt)
                .set(RefreshTokenEntity::getRevokedAt, LocalDateTime.now())
                .set(RefreshTokenEntity::getRevokeReason, reason));
    }

    private BizException handleRevoked(RefreshTokenEntity stored) {
        if (stored == null) {
            return new BizException(ResultCode.UNAUTHORIZED.code(), "刷新票无效，请重新登录");
        }
        if (!"rotate".equals(stored.getRevokeReason())) {
            return new BizException(ResultCode.UNAUTHORIZED.code(), "登录状态已失效，请重新登录");
        }
        long elapsed = stored.getRevokedAt() == null
                ? Long.MAX_VALUE
                : Duration.between(stored.getRevokedAt(), LocalDateTime.now()).getSeconds();
        if (elapsed <= keyStore.refreshReuseGraceSeconds()) {
            return new BizException(ResultCode.UNAUTHORIZED.code(), "刷新票已轮换，请重新登录");
        }
        int count = revokeAllForUser(stored.getUserId(), "reuse");
        log.warn("[md-iam] 检测到刷新票重放 user={}：已作废该用户全部刷新票（{} 张），需重新登录",
                stored.getUserId(), count);
        return new BizException(ResultCode.UNAUTHORIZED.code(), "登录状态已失效，请重新登录");
    }

    private RefreshTokenEntity find(String tokenHash) {
        return refreshTokenMapper.selectOne(Wrappers.<RefreshTokenEntity>lambdaQuery()
                .eq(RefreshTokenEntity::getTokenHash, tokenHash)
                .last("LIMIT 1"));
    }

    /** 清理早已过期的票。保留一天是为了让"过期后立刻重放"也能被识别成重放。 */
    @Scheduled(fixedDelayString = "${md.iam.refresh.purge-ms:3600000}")
    public int purgeExpired() {
        int count = refreshTokenMapper.delete(Wrappers.<RefreshTokenEntity>lambdaQuery()
                .lt(RefreshTokenEntity::getExpiresAt, LocalDateTime.now().minus(PURGE_RETENTION)));
        if (count > 0) {
            log.info("[md-iam] 清理过期刷新票 {} 张", count);
        }
        return count;
    }

    /** 供排查用：某用户当前还有几张有效票。 */
    public List<Long> activeTokenIds(Long userId) {
        return refreshTokenMapper.selectList(Wrappers.<RefreshTokenEntity>lambdaQuery()
                        .eq(RefreshTokenEntity::getUserId, userId)
                        .isNull(RefreshTokenEntity::getRevokedAt)
                        .gt(RefreshTokenEntity::getExpiresAt, LocalDateTime.now()))
                .stream()
                .map(RefreshTokenEntity::getId)
                .toList();
    }
}

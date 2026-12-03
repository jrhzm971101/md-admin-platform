package com.md.admin.iam.service;

import com.md.admin.common.core.api.ResultCode;
import com.md.admin.common.core.exception.BizException;
import com.md.admin.iam.security.JwtKeyStore;
import com.md.admin.iam.security.Tokens;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.dao.EmptyResultDataAccessException;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Duration;
import java.time.LocalDateTime;
import java.util.List;

/**
 * 刷新票：签发、轮换、作废、重放检测。
 *
 * <p>为什么访问票（JWT）之外还要有刷新票：JWT 是无状态的，签出去就收不回来。
 * 想要"能续期、能登出、撤销后立刻失效"，就必须有一张<b>有状态</b>的票兜底。
 * 于是分工是：访问票短命（默认 30 分钟）+ 刷新票长命（默认 7 天）且一次一换。
 *
 * <p>库里只存刷新票的 SHA-256，明文只在签发那一刻给客户端一次。
 */
@Service
public class RefreshTokenService {

    private static final Logger log = LoggerFactory.getLogger(RefreshTokenService.class);

    private static final String COLUMNS =
            "id, user_id, auth_provider, expires_at, revoked_at, revoke_reason";

    /** 过期票的保留时长：留一小段是为了让"刚过期就被重放"也能命中重放检测。 */
    private static final Duration PURGE_RETENTION = Duration.ofDays(1);

    private final JdbcTemplate jdbc;
    private final JwtKeyStore keyStore;

    public RefreshTokenService(JdbcTemplate jdbc, JwtKeyStore keyStore) {
        this.jdbc = jdbc;
        this.keyStore = keyStore;
    }

    /** 轮换结果：新票 + 这张票属于谁（换票时要重新读用户，角色可能已经变了）。 */
    public record Rotation(long userId, String authProvider, String refreshToken) {
    }

    private record Stored(long id, long userId, String authProvider, LocalDateTime expiresAt,
                          LocalDateTime revokedAt, String revokeReason) {
    }

    /** 签发一张刷新票，返回明文（调用方负责放进响应体，别再落任何日志）。 */
    public String issue(Long userId, String authProvider) {
        String raw = Tokens.newOpaqueToken();
        LocalDateTime expiresAt = LocalDateTime.now().plusSeconds(keyStore.refreshTtlSeconds());
        jdbc.update("INSERT INTO refresh_token(user_id, token_hash, auth_provider, expires_at) VALUES (?,?,?,?)",
                userId, Tokens.sha256Hex(raw), authProvider, Timestamp.valueOf(expiresAt));
        return raw;
    }

    /**
     * 用旧票换一套新票。失败一律抛 401，让客户端回到登录页。
     *
     * <p>顺序很关键：<b>先抢占式作废旧票，再签发新票</b>。
     * 反过来的话，"同一个票并发换两次"会发出两张都有效的新票。
     */
    public Rotation rotate(String presented) {
        if (presented == null || presented.isBlank()) {
            throw new BizException(ResultCode.UNAUTHORIZED.code(), "缺少刷新票");
        }
        String presentedHash = Tokens.sha256Hex(presented);
        Stored stored = find(presentedHash);
        if (stored == null) {
            throw new BizException(ResultCode.UNAUTHORIZED.code(), "刷新票无效，请重新登录");
        }
        if (stored.revokedAt() != null) {
            throw handleRevoked(stored);
        }
        if (stored.expiresAt().isBefore(LocalDateTime.now())) {
            throw new BizException(ResultCode.UNAUTHORIZED.code(), "登录已过期，请重新登录");
        }

        int changed = jdbc.update("UPDATE refresh_token SET revoked_at = ?, revoke_reason = 'rotate' "
                + "WHERE id = ? AND revoked_at IS NULL", Timestamp.valueOf(LocalDateTime.now()), stored.id());
        if (changed == 0) {
            throw handleRevoked(find(presentedHash));
        }

        String next = issue(stored.userId(), stored.authProvider());
        jdbc.update("UPDATE refresh_token SET replaced_by_hash = ? WHERE id = ?",
                Tokens.sha256Hex(next), stored.id());
        return new Rotation(stored.userId(), stored.authProvider(), next);
    }

    /** 登出：把这张刷新票作废。返回 false 表示它本来就已经作废/不存在（不报错，登出要幂等）。 */
    public boolean revoke(String presented, String reason) {
        if (presented == null || presented.isBlank()) {
            return false;
        }
        int n = jdbc.update("UPDATE refresh_token SET revoked_at = ?, revoke_reason = ? "
                        + "WHERE token_hash = ? AND revoked_at IS NULL",
                Timestamp.valueOf(LocalDateTime.now()), reason, Tokens.sha256Hex(presented));
        return n > 0;
    }

    /** "从所有设备登出"：作废该用户当前所有有效刷新票。 */
    public int revokeAllForUser(Long userId, String reason) {
        return jdbc.update("UPDATE refresh_token SET revoked_at = ?, revoke_reason = ? "
                        + "WHERE user_id = ? AND revoked_at IS NULL",
                Timestamp.valueOf(LocalDateTime.now()), reason, userId);
    }

    /**
     * 已经被作废的票又被拿来换票时的处理。
     *
     * <p>只有<b>被轮换掉</b>（revoke_reason=rotate）的票再出现，才构成重放信号 ——
     * 那意味着这张票被消费过、现在又被人拿来用，标准的"票被偷了"特征。
     * 此时：宽限窗口内（默认 60 秒）当作弱网重试（上一次刷新其实成功了、
     * 只是响应没回到客户端），只回 401 不动票链；超出窗口才作废该用户全部刷新票。
     *
     * <p>其余作废原因（logout / disabled / reuse）一律只回 401，**不扩散**：
     * 票本来就已经无效，攻击者什么也拿不到；而"在一个设备上连点两次登出"
     * 或"登出响应丢包后重试"都很常见，为这种良性动作把用户其他设备一起踢下线是 bug。
     */
    private BizException handleRevoked(Stored stored) {
        if (stored == null) {
            return new BizException(ResultCode.UNAUTHORIZED.code(), "刷新票无效，请重新登录");
        }
        if (!"rotate".equals(stored.revokeReason())) {
            return new BizException(ResultCode.UNAUTHORIZED.code(), "登录状态已失效，请重新登录");
        }
        long elapsed = stored.revokedAt() == null
                ? Long.MAX_VALUE
                : Duration.between(stored.revokedAt(), LocalDateTime.now()).getSeconds();
        if (elapsed <= keyStore.refreshReuseGraceSeconds()) {
            return new BizException(ResultCode.UNAUTHORIZED.code(), "刷新票已轮换，请重新登录");
        }
        int n = revokeAllForUser(stored.userId(), "reuse");
        log.warn("[md-iam] 检测到刷新票重放 user={}：已作废该用户全部刷新票（{} 张），需重新登录",
                stored.userId(), n);
        return new BizException(ResultCode.UNAUTHORIZED.code(), "登录状态已失效，请重新登录");
    }

    private Stored find(String tokenHash) {
        try {
            return jdbc.queryForObject("SELECT " + COLUMNS + " FROM refresh_token WHERE token_hash = ?",
                    RefreshTokenService::map, tokenHash);
        } catch (EmptyResultDataAccessException e) {
            return null;
        }
    }

    private static Stored map(ResultSet rs, int rowNum) throws SQLException {
        Timestamp revokedAt = rs.getTimestamp("revoked_at");
        return new Stored(rs.getLong("id"), rs.getLong("user_id"), rs.getString("auth_provider"),
                rs.getTimestamp("expires_at").toLocalDateTime(),
                revokedAt == null ? null : revokedAt.toLocalDateTime(),
                rs.getString("revoke_reason"));
    }

    /** 清理早已过期的票。保留一天是为了让"过期后立刻重放"也能被识别成重放。 */
    @Scheduled(fixedDelayString = "${md.iam.refresh.purge-ms:3600000}")
    public int purgeExpired() {
        int n = jdbc.update("DELETE FROM refresh_token WHERE expires_at < ?",
                Timestamp.valueOf(LocalDateTime.now().minus(PURGE_RETENTION)));
        if (n > 0) {
            log.info("[md-iam] 清理过期刷新票 {} 张", n);
        }
        return n;
    }

    /** 供排查用：某用户当前还有几张有效票。 */
    public List<Long> activeTokenIds(Long userId) {
        return jdbc.queryForList("SELECT id FROM refresh_token WHERE user_id = ? AND revoked_at IS NULL "
                + "AND expires_at > ?", Long.class, userId, Timestamp.valueOf(LocalDateTime.now()));
    }
}

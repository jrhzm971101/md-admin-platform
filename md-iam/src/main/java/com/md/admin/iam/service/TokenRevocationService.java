package com.md.admin.iam.service;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;

import java.sql.Timestamp;
import java.time.Instant;
import java.time.LocalDateTime;
import java.util.List;

/**
 * 访问票黑名单 + 权限变更事件，供网关拉取。
 *
 * <p>黑名单为什么不能只放在内存里：iam 重启一次，所有已登出的票就"复活"了。
 * 放库里的代价是每次校验多一次查询，所以只有提前作废的票才进表
 * （自然过期的票不需要任何人管），表大小 ≈ 访问票有效期内被作废的票数。
 *
 * <p>给下游的是<b>全量快照</b>，不是"按时间游标的增量"。两个理由都是踩过的：
 * <ul>
 *   <li>时间游标要求两边时钟一致。库里的时间列如果用 CURRENT_TIMESTAMP 填，用的是
 *       MySQL 服务端时钟（实测是 UTC），而应用算出来的游标是本机时钟（+08:00），
 *       {@code revoked_at > ?} 永远不成立 —— 网关首轮全量能拉到，之后再拉不到任何新票；</li>
 *   <li>DATETIME 只精确到秒。游标推到 T 之后，同一秒内写进来的票会被 {@code > T} 永久漏掉。</li>
 * </ul>
 *
 * <p>这张表被 {@link #purgeExpired()} 裁剪到"访问票有效期内"，本来就不大（默认 30 分钟窗口），
 * 每轮全量拉既便宜，又没有漏读的可能。
 */
@Service
public class TokenRevocationService {

    private static final Logger log = LoggerFactory.getLogger(TokenRevocationService.class);

    /** 单次快照最多返回多少张票。正常远达不到；撞到了说明清理任务没在跑。 */
    private static final int MAX_JTIS = 50_000;

    private final JdbcTemplate jdbc;

    public TokenRevocationService(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    /** 全量快照：还没自然过期的作废票 + 每人当前的权限版本。 */
    public record Snapshot(LocalDateTime pulledAt, List<String> revokedJtis, List<UserVersion> permissionChanges) {
    }

    public record UserVersion(String userId, int version) {
    }

    public void revoke(String jti, Long userId, Instant expiresAt, String reason) {
        if (jti == null || jti.isBlank() || expiresAt == null) {
            return;
        }
        jdbc.update("INSERT INTO revoked_token(jti, user_id, expires_at, reason, revoked_at) VALUES (?,?,?,?,?) "
                        + "ON DUPLICATE KEY UPDATE reason = VALUES(reason)",
                jti, userId, Timestamp.from(expiresAt), reason, Timestamp.valueOf(LocalDateTime.now()));
        log.info("[md-iam] 访问票已作废 jti={} user={} 原因={}", jti, userId, reason);
    }

    /** 这张票是不是被提前作废了。查不到就是没作废（自然过期的票走 exp 判断）。 */
    public boolean isRevoked(String jti) {
        if (jti == null || jti.isBlank()) {
            return false;
        }
        Integer count = jdbc.queryForObject("SELECT COUNT(*) FROM revoked_token WHERE jti = ?", Integer.class, jti);
        return count != null && count > 0;
    }

    /**
     * 全量快照。
     *
     * <p>已经自然过期的票不返回：那张票靠 exp 就进不来了，留着只是噪音。
     * 版本号取每人的最大值 —— 同一个人一天里可能变更多次，下游只关心"现在是多少"。
     */
    public Snapshot snapshot() {
        LocalDateTime now = LocalDateTime.now();
        List<String> jtis = jdbc.queryForList(
                "SELECT jti FROM revoked_token WHERE expires_at > ? ORDER BY id DESC LIMIT " + MAX_JTIS,
                String.class, Timestamp.valueOf(now));
        if (jtis.size() >= MAX_JTIS) {
            log.error("[md-iam] 作废票快照撞到上限 {} 张，清理任务可能没在跑，网关会漏拦", MAX_JTIS);
        }
        List<UserVersion> changes = jdbc.query(
                "SELECT user_id, MAX(version) AS version FROM permission_event GROUP BY user_id",
                (rs, i) -> new UserVersion(String.valueOf(rs.getLong("user_id")), rs.getInt("version")));
        return new Snapshot(now, jtis, changes);
    }

    /**
     * 清理已经自然过期的黑名单行：那张票本身已经无效，留着没人会再问。
     * 权限事件同样只留一天 —— 下游只要在窗口内拉到过，就已经固化在自己内存里了。
     */
    @Scheduled(fixedDelayString = "${md.iam.refresh.purge-ms:3600000}")
    public void purgeExpired() {
        LocalDateTime now = LocalDateTime.now();
        int jtis = jdbc.update("DELETE FROM revoked_token WHERE expires_at < ?", Timestamp.valueOf(now));
        int events = jdbc.update("DELETE FROM permission_event WHERE changed_at < ?",
                Timestamp.valueOf(now.minusDays(1)));
        if (jtis > 0 || events > 0) {
            log.info("[md-iam] 清理黑名单 {} 行、权限事件 {} 行", jtis, events);
        }
    }
}

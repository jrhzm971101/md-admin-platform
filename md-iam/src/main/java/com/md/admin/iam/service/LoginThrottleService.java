package com.md.admin.iam.service;

import com.md.admin.common.core.exception.BizException;
import com.md.admin.iam.config.IamProperties;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayDeque;
import java.util.Deque;
import java.util.Iterator;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * 登录防爆破：按账号锁定 + 按 IP 限速。
 *
 * <p>OOM 提醒：这里是**内存**实现，单实例够用，重启即清零。
 * 真要多实例部署，必须换成 Redis（否则每个实例各算一份，锁定形同虚设）。
 *
 * <p>两把尺子都要有：
 * <ul>
 *   <li>按账号：防"盯着一个账号猜密码"；</li>
 *   <li>按 IP：防"拿一个字典横扫所有账号"（每个账号只错一两次，按账号根本锁不住）。</li>
 * </ul>
 * HTTP 状态用 429，让调用方一眼看出"是被限流了，不是密码错"。
 */
@Service
public class LoginThrottleService {

    private static final Logger log = LoggerFactory.getLogger(LoginThrottleService.class);

    /** 业务码里没有 429，这里直接用 HTTP 语义值 —— 前端要能区分"密码错"和"先别试了"。 */
    public static final int TOO_MANY_REQUESTS = 429;

    private static final Duration IP_WINDOW = Duration.ofMinutes(1);
    private static final Duration IDLE_EVICT = Duration.ofHours(1);

    private final IamProperties props;
    private final Clock clock;

    private final Map<String, Failures> failuresByUser = new ConcurrentHashMap<>();
    private final Map<String, Deque<Instant>> hitsByIp = new ConcurrentHashMap<>();

    // 两个构造函数必须标一个给 Spring 用，否则它选不出来（实测直接启动失败）。
    @Autowired
    public LoginThrottleService(IamProperties props) {
        this(props, Clock.systemDefaultZone());
    }

    /** 测试用：塞一个固定时钟，才能把"锁定 10 分钟"这种事在毫秒内验证完。 */
    LoginThrottleService(IamProperties props, Clock clock) {
        this.props = props;
        this.clock = clock;
    }

    /** 登录前先问一句能不能试。锁着就抛 429，别去查库、更别去比对口令。 */
    public void checkAllowed(String username, String ip) {
        Failures failures = failuresByUser.get(key(username));
        if (failures != null && failures.lockedUntil != null && failures.lockedUntil.isAfter(clock.instant())) {
            long minutes = Math.max(1, Duration.between(clock.instant(), failures.lockedUntil).toMinutes() + 1);
            throw new BizException(TOO_MANY_REQUESTS,
                    "密码错误次数过多，账号已临时锁定，请 " + minutes + " 分钟后再试");
        }
        if (ipHits(ip) >= props.getLogin().getIpMaxPerMinute()) {
            log.warn("[md-iam] IP {} 一分钟内登录尝试超过 {} 次，已拒绝", ip, props.getLogin().getIpMaxPerMinute());
            throw new BizException(TOO_MANY_REQUESTS, "登录尝试过于频繁，请稍后再试");
        }
    }

    public void recordFailure(String username, String ip) {
        recordIp(ip);
        if (username == null || username.isBlank()) {
            return;
        }
        Failures failures = failuresByUser.computeIfAbsent(key(username), k -> new Failures());
        synchronized (failures) {
            failures.failures++;
            failures.touchedAt = clock.instant();
            if (failures.failures >= props.getLogin().getMaxFailures()) {
                failures.lockedUntil = clock.instant().plusSeconds(props.getLogin().getLockSeconds());
                failures.failures = 0;
                log.warn("[md-iam] 账号 {} 连续失败达 {} 次，锁定 {} 秒",
                        username, props.getLogin().getMaxFailures(), props.getLogin().getLockSeconds());
            }
        }
    }

    /** 成功登录：清掉账号的失败计数（IP 的尝试记录仍然保留，那是限速不是惩罚）。 */
    public void recordSuccess(String username, String ip) {
        recordIp(ip);
        if (username != null && !username.isBlank()) {
            failuresByUser.remove(key(username));
        }
    }

    private int ipHits(String ip) {
        Deque<Instant> hits = hitsByIp.get(key(ip));
        if (hits == null) {
            return 0;
        }
        synchronized (hits) {
            purgeOldHits(hits);
            return hits.size();
        }
    }

    private void recordIp(String ip) {
        Deque<Instant> hits = hitsByIp.computeIfAbsent(key(ip), k -> new ArrayDeque<>());
        synchronized (hits) {
            purgeOldHits(hits);
            hits.addLast(clock.instant());
        }
    }

    private void purgeOldHits(Deque<Instant> hits) {
        Instant floor = clock.instant().minus(IP_WINDOW);
        while (!hits.isEmpty() && hits.peekFirst().isBefore(floor)) {
            hits.pollFirst();
        }
    }

    /** 周期性清掉闲置条目：内存实现最大的毛病就是只增不减。 */
    @Scheduled(fixedDelay = 600_000L)
    public void evictIdle() {
        Instant floor = clock.instant().minus(IDLE_EVICT);
        failuresByUser.entrySet().removeIf(entry -> entry.getValue().touchedAt.isBefore(floor)
                && (entry.getValue().lockedUntil == null || entry.getValue().lockedUntil.isBefore(clock.instant())));
        for (Iterator<Map.Entry<String, Deque<Instant>>> it = hitsByIp.entrySet().iterator(); it.hasNext(); ) {
            Deque<Instant> hits = it.next().getValue();
            synchronized (hits) {
                purgeOldHits(hits);
                if (hits.isEmpty()) {
                    it.remove();
                }
            }
        }
    }

    private static String key(String value) {
        // 前缀避免"用户名恰好等于某个 IP"时互相污染。
        return value == null ? "?" : value.toLowerCase();
    }

    private static final class Failures {
        private int failures;
        private Instant lockedUntil;
        private Instant touchedAt = Instant.now();
    }
}

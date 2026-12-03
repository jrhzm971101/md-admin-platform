package com.md.admin.gateway.security;

import com.md.admin.gateway.config.MdGatewayProperties;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.web.reactive.function.client.WebClient;

import java.time.Duration;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * 令牌作废状态的内存缓存。
 *
 * <p>网关不逐请求回查 iam（那等于给每个请求加一次远程调用），而是每隔
 * {@code md.gateway.revocation.refresh-ms}（默认 10 秒）拉一份<b>全量快照</b>回来，
 * 整体替换本地缓存："眼下有哪些票被作废了、每个人的权限版本是多少"。
 *
 * <p>为什么拉快照而不是增量：增量要维护一个游标，游标一旦偏了（两边时钟不一致、
 * 同一秒写入、越序提交）就会<b>永久漏掉</b>某些票，而漏掉的表现是"登出了但票还能用"，
 * 不报错、没人发现。全量快照没有游标，也就没有这类失败模式；代价只是每轮多传一点数据，
 * 而 iam 那边的表被裁剪在"访问票有效期内"（默认 30 分钟窗口），本来就很小。
 * 附带好处是自愈：iam 重启、网关重启、某一轮拉失败，下一轮自动追平。
 *
 * <p>两条都要缓存，因为它们解决的是两个问题：
 * <ul>
 *   <li>jti 黑名单 —— 登出/踢人后，那张还没过期的访问票立刻不能再进任何平台；</li>
 *   <li>权限版本 pv —— 把人移出数据平台后，他手上那张"带旧 pv 的票"立刻失效，
 *       不用等访问票自然过期。</li>
 * </ul>
 *
 * <p><b>已知取舍（必须知道，不是"顺手就有的"）：</b>
 * <ul>
 *   <li>拉取失败时保留旧快照、不退化为"全部放行"以外的任何状态：即
 *       网关刚启动、iam 又连不上时，缓存是空的 —— 此时不拦任何票（fail-open）。
 *       宁可让登出多等一会儿，也不能因为 iam 抖一下就把整个门户锁死。</li>
 *   <li>生效有最多一个轮询周期的延迟（默认 10 秒）。</li>
 *   <li>只覆盖走网关的流量。本地前端直连 9092 时绕过了网关，也绕过了这份校验。</li>
 * </ul>
 */
@Component
public class TokenRevocationCache {

    private static final Logger log = LoggerFactory.getLogger(TokenRevocationCache.class);

    /** 单机上限，防止长期运行后集合无限增长（jti 互不相同，多余的老条目没有价值）。 */
    private static final int MAX_JTIS = 50_000;

    private final MdGatewayProperties properties;
    private final WebClient webClient;

    private volatile Set<String> revokedJtis = Set.of();
    private volatile Map<String, Integer> userVersions = Map.of();
    private volatile boolean everLoaded;

    public TokenRevocationCache(MdGatewayProperties properties, WebClient.Builder webClientBuilder) {
        this.properties = properties;
        this.webClient = webClientBuilder.baseUrl(properties.getRevocation().getIamBaseUrl()).build();
    }

    @Scheduled(fixedDelayString = "${md.gateway.revocation.refresh-ms:10000}",
            initialDelayString = "${md.gateway.revocation.initial-delay-ms:5000}")
    public void refresh() {
        if (!properties.getRevocation().isEnabled()) {
            return;
        }
        // 每轮的心跳只在 DEBUG：排查"网关到底有没有在拉"时把本包日志开到 DEBUG。
        log.debug("[md-gateway] 拉取作废票/权限版本快照");
        try {
            SnapshotResponse response = webClient.get()
                    .uri("/api/auth/revocations")
                    .header("X-Internal-Token", properties.getRevocation().getInternalToken())
                    .retrieve()
                    .bodyToMono(SnapshotResponse.class)
                    .block(Duration.ofSeconds(5));

            if (response == null || response.data() == null) {
                // 静默丢弃是观测盲区：拉不到 data 时必须留痕，否则"校验没生效"会查不出来。
                log.warn("[md-gateway] 令牌作废快照响应异常（code={}, msg={}）", 
                        response == null ? "null" : response.code(),
                        response == null ? "null" : response.msg());
                return;
            }
            apply(response.data());
            if (!everLoaded) {
                log.info("[md-gateway] 令牌作废快照已就绪：黑名单 {} 条、权限变更 {} 人",
                        revokedJtis.size(), userVersions.size());
            }
            everLoaded = true;
        } catch (Exception e) {
            // 保留旧快照即可：拉不到不代表"没人被登出"，不代表可以放行，
            // 但我们也没有新信息可用，只能等下一轮。这里只记一次警告级别的日志，不刷屏。
            log.warn("[md-gateway] 拉取令牌作废快照失败，继续使用上一次的快照: {}", e.getMessage());
        }
    }

    /**
     * 用快照整体替换缓存。
     *
     * <p>替换而不是合并：合并只能让黑名单变大，iam 那边清理掉的行（票已自然过期）
     * 在我们这里永远删不掉，跑久就是只涨不跌的一坨内存；而"哪些票还有效"这件事
     * 只有 iam 说了算。
     */
    private void apply(Snapshot data) {
        Set<String> nextJtis = data.revokedJtis() == null ? Set.of() : new HashSet<>(data.revokedJtis());
        if (nextJtis.size() > MAX_JTIS) {
            // 服务端已经 LIMIT 过了，走到这里说明两边对上上限的理解不一致。
            // 兜底截断不保证留下的都是最新的，撞上它就是上游出了问题，看这条 error 日志。
            log.error("[md-gateway] 快照返回 {} 张作废票，超过上限 {}，本轮只保留一部分", nextJtis.size(), MAX_JTIS);
            List<String> trimmed = new ArrayList<>(nextJtis).subList(0, MAX_JTIS);
            nextJtis = new HashSet<>(trimmed);
        }
        int added = 0;
        for (String jti : nextJtis) {
            if (!revokedJtis.contains(jti)) {
                added++;
            }
        }
        if (added > 0) {
            log.info("[md-gateway] 收到 {} 张新作废票，当前黑名单 {} 条", added, nextJtis.size());
        }
        revokedJtis = Set.copyOf(nextJtis);

        Map<String, Integer> nextVersions = new HashMap<>();
        if (data.permissionChanges() != null) {
            for (UserVersion change : data.permissionChanges()) {
                // 同一用户可能不止一条，取最大的那个版本号。
                nextVersions.merge(change.userId(), change.version(), Math::max);
            }
        }
        userVersions = Map.copyOf(nextVersions);
    }

    /** 这张访问票是不是已经被提前作废（登出/踢下线）。 */
    public boolean isRevoked(String jti) {
        return jti != null && revokedJtis.contains(jti);
    }

    /**
     * 票里的权限版本是不是已经过期。
     *
     * <p>票没有 pv（本次改造之前签发的）一律放行：否则一上线就把所有在线用户判失效，
     * 那是把"安全加固"做成了"全员掉线"。这类票最多个把小时就自然淘汰完了。
     */
    public boolean isPermissionStale(String userId, Integer tokenVersion) {
        if (userId == null || tokenVersion == null) {
            return false;
        }
        Integer current = userVersions.get(userId);
        return current != null && tokenVersion < current;
    }

    /** 是否成功拉到过快照。用来区分"确实没人被登出"和"还没拉到过"。 */
    public boolean isReady() {
        return everLoaded;
    }

    public int revokedCount() {
        return revokedJtis.size();
    }

    /** 与 iam 的 /api/auth/revocations 契约对应。字段名不能改。 */
    public record SnapshotResponse(int code, String msg, Snapshot data) {
    }

    public record Snapshot(String pulledAt, List<String> revokedJtis, List<UserVersion> permissionChanges) {
    }

    public record UserVersion(String userId, int version) {
    }
}

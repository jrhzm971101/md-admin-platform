package com.md.admin.gateway.config;

import lombok.Data;
import org.springframework.boot.context.properties.ConfigurationProperties;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 网关配置：校验参数 + 路由表。
 *
 * <p>路由表在配置文件的 {@code md.gateway.routes}（不是 Gateway 原生的
 * {@code spring.cloud.gateway.server.webflux.routes} —— 那条路在当前版本下有绑定缺陷，
 * 见 application.yml 里那段注释）。配置里只有数据，翻译成 RouteDefinition 的代码在
 * {@link GatewayRoutesConfig}。
 *
 * <pre>
 * md.gateway:
 *   jwks-uri: http://md-iam:9090/auth/jwks   # 验签拉 md-iam 公钥
 *   permit-all:
 *     - /api/auth/login
 *     - /api/auth/callback/**
 *     - /auth/**
 *     - /actuator/health
 * </pre>
 */
@Data
@ConfigurationProperties(prefix = "md.gateway")
public class MdGatewayProperties {

    /** md-iam JWKS 地址。 */
    private String jwksUri = "http://localhost:9090/auth/jwks";

    /** md-iam 签发者,配置后校验 JWT 的 iss。 */
    private String issuer = "";

    /** 匿名放行路径。 */
    private List<String> permitAll = new ArrayList<>();

    /** 路径前缀 -> 平台编码,用于成员粗准入;未命中的路径不做平台校验。 */
    private Map<String, String> platformPrefixes = new LinkedHashMap<>();

    /** 路由表。数据来自 application.yml 的 md.gateway.routes。 */
    private List<RouteSpec> routes = new ArrayList<>();

    private Revocation revocation = new Revocation();

    /**
     * 一条路由的配置形态。
     *
     * <p><b>必须是 record（构造器绑定），不能改回带 getter/setter 的普通类。</b>
     * 实测（Boot 3.5.2 + YAML 属性源）：JavaBeanBinder 在同一个 bean 里"List 属性之后
     * 还有标量属性"时会**静默丢掉**那个标量 —— 按字母序绑定的顺序是 id / predicates / uri，
     * predicates 是 List，紧跟其后的 uri 就绑不上了：不报错、不打日志，值直接是 null。
     * 换成 record 走构造器绑定，三个字段都正常。这个坑在真实 Gateway 的
     * RouteDefinition 上表现完全一样（predicates/filters 在 uri 之前，于是 uri 永远是 null）。
     *
     * @param id         路由 id，日志里用它定位是哪一条
     * @param uri        目标地址，服务发现形式如 {@code lb://md-iam}
     * @param predicates 断言，写法同 Gateway 文档，如 {@code Path=/data-platform/**}；
     *                   多个断言之间是 AND，一条路由的多个路径要写在同一个 Path 里用逗号分隔
     */
    public record RouteSpec(String id, String uri, List<String> predicates) {
    }

    /**
     * 令牌作废状态的增量拉取。网关不逐请求回查 iam，只按这个周期拉一份快照
     * （见 {@link com.md.admin.gateway.security.TokenRevocationCache}）。
     */
    @Data
    public static class Revocation {

        private boolean enabled = true;

        /** md-iam 地址（直连，不走网关自己）。 */
        private String iamBaseUrl = "http://localhost:9090";

        /** 拉快照要带的共享密钥，必须与 md.iam.revocation.internal-token 一致。 */
        private String internalToken = "";

        /** 拉取周期（毫秒）。10 秒 = 登出/踢人最多 10 秒后全网生效。 */
        private long refreshMs = 10_000;
    }
}
